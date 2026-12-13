package sshrev

import (
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/binary"
	"encoding/pem"
	"fmt"
	"io"
	"net"
	"strings"
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
)

func generateEd25519Pair(t *testing.T) (ssh.Signer, string) {
	t.Helper()
	_, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	block, err := ssh.MarshalPrivateKey(priv, "")
	if err != nil {
		t.Fatal(err)
	}
	pemStr := string(pem.EncodeToMemory(block))
	signer, err := ssh.NewSignerFromKey(priv)
	if err != nil {
		t.Fatal(err)
	}
	return signer, pemStr
}

func TestReverseSSHTunnelAndHostKeyPinning(t *testing.T) {
	// 1. 启动本地 Target HTTP/Echo 服务
	targetLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer targetLn.Close()
	go func() {
		for {
			c, err := targetLn.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				buf := make([]byte, 64)
				n, _ := conn.Read(buf)
				_, _ = conn.Write(append([]byte("ECHO:"), buf[:n]...))
			}(c)
		}
	}()

	// 2. 启动内存 Mock SSH Server（支持 tcpip-forward 反向转发）
	hostSigner, _ := generateEd25519Pair(t)
	clientSigner, clientPEM := generateEd25519Pair(t)
	expectedHostFp := ssh.FingerprintSHA256(hostSigner.PublicKey())

	srvCfg := &ssh.ServerConfig{
		PublicKeyCallback: func(_ ssh.ConnMetadata, key ssh.PublicKey) (*ssh.Permissions, error) {
			if bytes.Equal(key.Marshal(), clientSigner.PublicKey().Marshal()) {
				return &ssh.Permissions{}, nil
			}
			return nil, fmt.Errorf("unauthorized")
		},
	}
	srvCfg.AddHostKey(hostSigner)

	sshLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer sshLn.Close()

	remoteBoundAddrCh := make(chan string, 2)
	go func() {
		for {
			tcpConn, err := sshLn.Accept()
			if err != nil {
				return
			}
			go func(c net.Conn) {
				defer c.Close()
				sConn, chans, reqs, err := ssh.NewServerConn(c, srvCfg)
				if err != nil {
					return
				}
				go func() {
					for ch := range chans {
						_ = ch.Reject(ssh.Prohibited, "not allowed")
					}
				}()
				for req := range reqs {
					if req.Type == "tcpip-forward" {
						// 解析 bindAddr 与 bindPort
						var payload struct {
							Addr string
							Port uint32
						}
						_ = ssh.Unmarshal(req.Payload, &payload)
						fwdLn, err := net.Listen("tcp", "127.0.0.1:0")
						if err != nil {
							_ = req.Reply(false, nil)
							continue
						}
						assignedPort := uint32(fwdLn.Addr().(*net.TCPAddr).Port)
						var replyBuf [4]byte
						binary.BigEndian.PutUint32(replyBuf[:], assignedPort)
						_ = req.Reply(true, replyBuf[:])
						remoteBoundAddrCh <- fwdLn.Addr().String()

						go func() {
							defer fwdLn.Close()
							rc, err := fwdLn.Accept()
							if err != nil {
								return
							}
							defer rc.Close()
							openPayload := ssh.Marshal(struct {
								DestAddr   string
								DestPort   uint32
								OriginAddr string
								OriginPort uint32
							}{
								DestAddr:   payload.Addr,
								DestPort:   assignedPort,
								OriginAddr: "127.0.0.1",
								OriginPort: 12345,
							})
							ch, reqs2, err := sConn.OpenChannel("forwarded-tcpip", openPayload)
							if err != nil {
								return
							}
							go ssh.DiscardRequests(reqs2)
							defer ch.Close()
							go func() { _, _ = io.Copy(ch, rc) }()
							_, _ = io.Copy(rc, ch)
						}()
					} else if req.WantReply {
						_ = req.Reply(true, nil)
					}
				}
			}(tcpConn)
		}
	}()

	// 3. 测试错误主机指纹被拒绝
	mgrBad := NewManager()
	if err := mgrBad.Start(Config{
		ServerAddr:     sshLn.Addr().String(),
		User:           "tester",
		PrivateKeyPEM:  clientPEM,
		HostKeySHA256:  "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
		RemoteBindAddr: "127.0.0.1:0",
		TargetAddr:     targetLn.Addr().String(),
	}); err != nil {
		t.Fatal(err)
	}
	time.Sleep(350 * time.Millisecond)
	badSt := mgrBad.Status()
	if badSt.Connected || !strings.Contains(badSt.LastError, "指纹不匹配") {
		t.Fatalf("期望错误指纹被拦截，实际状态: %+v", badSt)
	}
	_ = mgrBad.Stop()

	// 4. 测试正确指纹建立隧道并双向透传数据
	mgr := NewManager()
	if err := mgr.Start(Config{
		ServerAddr:     sshLn.Addr().String(),
		User:           "tester",
		PrivateKeyPEM:  clientPEM,
		HostKeySHA256:  expectedHostFp,
		RemoteBindAddr: "127.0.0.1:0",
		TargetAddr:     targetLn.Addr().String(),
	}); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = mgr.Stop() }()

	var boundAddr string
	select {
	case boundAddr = <-remoteBoundAddrCh:
	case <-time.After(3 * time.Second):
		t.Fatalf("等待 SSH 反向转发端口就绪超时，状态=%+v", mgr.Status())
	}

	cliConn, err := net.DialTimeout("tcp", boundAddr, 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer cliConn.Close()
	_, _ = cliConn.Write([]byte("HELLO-ESP32"))
	resp := make([]byte, 32)
	n, _ := cliConn.Read(resp)
	if string(resp[:n]) != "ECHO:HELLO-ESP32" {
		t.Fatalf("期望透传回 ECHO:HELLO-ESP32，实际 %q", string(resp[:n]))
	}
}
