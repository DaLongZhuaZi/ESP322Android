package transport

import (
	"encoding/binary"
	"fmt"
	"net"
	"strings"
	"sync"
	"time"
)

type MDNSService struct {
	Instance   string            `json:"instance"`
	Host       string            `json:"host"`
	IP         string            `json:"ip"`
	Port       int               `json:"port"`
	Endpoint   string            `json:"endpoint"`
	Attributes map[string]string `json:"attributes,omitempty"`
}

// DiscoverLAN 发送标准 mDNS PTR QU 查询 (_espbridge._tcp.local.) 并收集局域网响应。
func DiscoverLAN(timeout time.Duration) ([]MDNSService, error) {
	if timeout <= 0 {
		timeout = 2000 * time.Millisecond
	}
	mcastAddr, err := net.ResolveUDPAddr("udp4", "224.0.0.251:5353")
	if err != nil {
		return nil, err
	}
	query := buildMDNSQuery("_espbridge._tcp.local.")

	localIPs := activeMulticastIPv4s()
	if len(localIPs) == 0 {
		localIPs = []net.IP{net.IPv4zero}
	}

	var mu sync.Mutex
	instances := make(map[string]*MDNSService)
	hostIPs := make(map[string]string)

	var wg sync.WaitGroup
	var firstErr error
	var successCount int

	for _, ip := range localIPs {
		conn, err := net.ListenUDP("udp4", &net.UDPAddr{IP: ip, Port: 0})
		if err != nil {
			if firstErr == nil {
				firstErr = err
			}
			continue
		}
		if _, err := conn.WriteToUDP(query, mcastAddr); err != nil {
			if firstErr == nil {
				firstErr = err
			}
			_ = conn.Close()
			continue
		}
		successCount++
		_ = conn.SetReadDeadline(time.Now().Add(timeout))
		wg.Add(1)
		go func(c *net.UDPConn) {
			defer wg.Done()
			defer c.Close()
			buf := make([]byte, 4096)
			for {
				n, _, err := c.ReadFromUDP(buf)
				if err != nil {
					break
				}
				mu.Lock()
				parseMDNSPacket(buf[:n], instances, hostIPs)
				mu.Unlock()
			}
		}(conn)
	}
	wg.Wait()

	if successCount == 0 && firstErr != nil {
		return nil, firstErr
	}

	var result []MDNSService
	for _, svc := range instances {
		if svc.IP == "" && svc.Host != "" {
			if ip, ok := hostIPs[strings.ToLower(svc.Host)]; ok {
				svc.IP = ip
			}
		}
		if svc.IP != "" && svc.Port > 0 {
			svc.Endpoint = fmt.Sprintf("https://%s:%d", svc.IP, svc.Port)
			result = append(result, *svc)
		}
	}
	return result, nil
}

func activeMulticastIPv4s() []net.IP {
	ifaces, err := net.Interfaces()
	if err != nil {
		return nil
	}
	var ips []net.IP
	for _, iface := range ifaces {
		if (iface.Flags&net.FlagUp) == 0 || (iface.Flags&net.FlagMulticast) == 0 || (iface.Flags&net.FlagLoopback) != 0 {
			continue
		}
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, addr := range addrs {
			ipNet, ok := addr.(*net.IPNet)
			if !ok {
				continue
			}
			ip4 := ipNet.IP.To4()
			if ip4 == nil || ip4.IsLoopback() || ip4.IsLinkLocalUnicast() {
				continue
			}
			ips = append(ips, ip4)
		}
	}
	return ips
}

func buildMDNSQuery(service string) []byte {
	var pkt []byte
	pkt = append(pkt, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0)
	for _, label := range strings.Split(strings.TrimSuffix(service, "."), ".") {
		pkt = append(pkt, byte(len(label)))
		pkt = append(pkt, []byte(label)...)
	}
	pkt = append(pkt, 0)     // root
	pkt = append(pkt, 0, 12) // QTYPE = PTR
	pkt = append(pkt, 0x80, 1) // QCLASS = IN + QU(单播响应)
	return pkt
}

func parseMDNSPacket(pkt []byte, instances map[string]*MDNSService, hostIPs map[string]string) {
	if len(pkt) < 12 {
		return
	}
	qdCount := int(binary.BigEndian.Uint16(pkt[4:6]))
	anCount := int(binary.BigEndian.Uint16(pkt[6:8]))
	nsCount := int(binary.BigEndian.Uint16(pkt[8:10]))
	arCount := int(binary.BigEndian.Uint16(pkt[10:12]))

	off := 12
	for i := 0; i < qdCount; i++ {
		_, next, ok := readDNSName(pkt, off)
		if !ok || next+4 > len(pkt) {
			return
		}
		off = next + 4
	}

	totalRR := anCount + nsCount + arCount
	for i := 0; i < totalRR; i++ {
		name, next, ok := readDNSName(pkt, off)
		if !ok || next+10 > len(pkt) {
			return
		}
		rrType := binary.BigEndian.Uint16(pkt[next : next+2])
		rdLen := int(binary.BigEndian.Uint16(pkt[next+8 : next+10]))
		rdataOff := next + 10
		if rdataOff+rdLen > len(pkt) {
			return
		}
		switch rrType {
		case 12: // PTR
			if target, _, ok := readDNSName(pkt, rdataOff); ok && strings.Contains(strings.ToLower(name), "_espbridge._tcp") {
				key := strings.ToLower(target)
				if _, exists := instances[key]; !exists {
					instances[key] = &MDNSService{Instance: target, Attributes: make(map[string]string)}
				}
			}
		case 33: // SRV
			if rdLen >= 6 {
				port := int(binary.BigEndian.Uint16(pkt[rdataOff+4 : rdataOff+6]))
				if target, _, ok := readDNSName(pkt, rdataOff+6); ok {
					key := strings.ToLower(name)
					svc := instances[key]
					if svc == nil {
						svc = &MDNSService{Instance: name, Attributes: make(map[string]string)}
						instances[key] = svc
					}
					svc.Port = port
					svc.Host = target
				}
			}
		case 16: // TXT
			key := strings.ToLower(name)
			svc := instances[key]
			if svc == nil {
				svc = &MDNSService{Instance: name, Attributes: make(map[string]string)}
				instances[key] = svc
			}
			pos := rdataOff
			end := rdataOff + rdLen
			for pos < end {
				ln := int(pkt[pos])
				pos++
				if pos+ln > end {
					break
				}
				kv := string(pkt[pos : pos+ln])
				if k, v, found := strings.Cut(kv, "="); found {
					svc.Attributes[k] = v
				}
				pos += ln
			}
		case 1: // A
			if rdLen == 4 {
				ip := net.IP(pkt[rdataOff : rdataOff+4]).String()
				hostIPs[strings.ToLower(name)] = ip
			}
		}
		off = rdataOff + rdLen
	}
}

func readDNSName(pkt []byte, off int) (string, int, bool) {
	var labels []string
	cur := off
	jumped := false
	retOff := 0
	for steps := 0; steps < 64; steps++ {
		if cur >= len(pkt) {
			return "", 0, false
		}
		ln := int(pkt[cur])
		if ln == 0 {
			if !jumped {
				retOff = cur + 1
			}
			return strings.Join(labels, "."), retOff, true
		}
		if (ln & 0xC0) == 0xC0 {
			if cur+1 >= len(pkt) {
				return "", 0, false
			}
			ptr := int(binary.BigEndian.Uint16(pkt[cur:cur+2]) & 0x3FFF)
			if !jumped {
				retOff = cur + 2
				jumped = true
			}
			cur = ptr
			continue
		}
		cur++
		if cur+ln > len(pkt) {
			return "", 0, false
		}
		labels = append(labels, string(pkt[cur:cur+ln]))
		cur += ln
	}
	return "", 0, false
}
