package client

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/gorilla/websocket"
)

type APIError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type HealthResponse struct {
	Status     string `json:"status"`
	APIVersion string `json:"apiVersion"`
	Service    string `json:"service"`
	NodeID     string `json:"nodeId,omitempty"`
	NodeName   string `json:"nodeName,omitempty"`
}

type NodeInfo struct {
	NodeID               string            `json:"nodeId"`
	NodeName             string            `json:"nodeName"`
	Model                string            `json:"model"`
	BatteryPercent       int               `json:"batteryPercent"`
	USBHostSupported     bool              `json:"usbHostSupported"`
	ActiveEndpoints      map[string]string `json:"activeEndpoints"`
	ConnectedDeviceCount int               `json:"connectedDeviceCount"`
}

type DeviceInfo struct {
	DeviceID       int     `json:"deviceId"`
	VendorID       int     `json:"vendorId"`
	ProductID      int     `json:"productId"`
	VendorIDHex    string  `json:"vendorIdHex"`
	ProductIDHex   string  `json:"productIdHex"`
	ProductName    *string `json:"productName,omitempty"`
	DriverName     string  `json:"driverName"`
	IsEspNativeUSB bool    `json:"isEspNativeUsb"`
	HasPermission  bool    `json:"hasPermission"`
	IsConnected    bool    `json:"isConnected"`
	LeaseOwner     *string `json:"leaseOwner,omitempty"`
}

type PairExchangeRequest struct {
	PairCode       string `json:"pairCode"`
	ClientName     string `json:"clientName"`
	RequestedScope string `json:"requestedScope"`
}

type PairExchangeResponse struct {
	ClientID string `json:"clientId"`
	Token    string `json:"token"`
	Scope    string `json:"scope"`
	NodeID   string `json:"nodeId"`
	NodeName string `json:"nodeName"`
}

type LeaseResponse struct {
	DeviceID      int    `json:"deviceId"`
	OwnerClientID string `json:"ownerClientId"`
	OwnerName     string `json:"ownerName"`
	ExpiresAtMs   int64  `json:"expiresAtMs"`
}

type ProbeResponse struct {
	Chip            string `json:"chip"`
	Architecture    string `json:"architecture"`
	InStubMode      bool   `json:"inStubMode"`
	SecureBoot      *bool  `json:"secureBoot,omitempty"`
	SecureDownload  *bool  `json:"secureDownload,omitempty"`
	FlashEncryption *bool  `json:"flashEncryption,omitempty"`
	JTAGDisabled    *bool  `json:"jtagDisabled,omitempty"`
}

type PartitionEntry struct {
	Type        int    `json:"type"`
	Subtype     int    `json:"subtype"`
	TypeName    string `json:"typeName"`
	SubtypeName string `json:"subtypeName"`
	Offset      int64  `json:"offset"`
	Size        int64  `json:"size"`
	Label       string `json:"label"`
	Encrypted   bool   `json:"encrypted"`
}

type PartitionsResponse struct {
	Partitions []PartitionEntry `json:"partitions"`
}

type FlashRegionRef struct {
	Offset int64  `json:"offset"`
	SHA256 string `json:"sha256"`
	Label  string `json:"label"`
}

type FlashOptions struct {
	BaudRate    int    `json:"baudRate"`
	FlashMode   string `json:"flashMode"`
	FlashFreq   string `json:"flashFreq"`
	FlashSize   string `json:"flashSize"`
	BeforeReset string `json:"beforeReset"`
	AfterReset  string `json:"afterReset"`
	UseStub     bool   `json:"useStub"`
	Compress    bool   `json:"compress"`
	VerifyMD5   bool   `json:"verifyMd5"`
	EraseAll    bool   `json:"eraseAll"`
}

type FlashJobRequest struct {
	Regions []FlashRegionRef `json:"regions"`
	Options FlashOptions     `json:"options"`
}

type FlashJobStatus struct {
	JobID           string  `json:"jobId"`
	Phase           string  `json:"phase"`
	ProgressPercent float64 `json:"progressPercent"`
	SpeedKBps       float64 `json:"speedKBps"`
	ETASeconds      *int    `json:"etaSeconds,omitempty"`
	Message         string  `json:"message"`
	Done            bool    `json:"done"`
	Success         bool    `json:"success"`
	Error           *string `json:"error,omitempty"`
}

type DumpResponse struct {
	SHA256 string `json:"sha256"`
	Size   int    `json:"size"`
}

type SerialWsFrame struct {
	Type       string `json:"type"`
	DataBase64 string `json:"dataBase64,omitempty"`
	Message    string `json:"message,omitempty"`
	TS         int64  `json:"ts,omitempty"`
	BaudRate   *int   `json:"baudRate,omitempty"`
	DTR        *bool  `json:"dtr,omitempty"`
	RTS        *bool  `json:"rts,omitempty"`
}

type MonitorResult struct {
	Matched bool     `json:"matched"`
	Reason  string   `json:"reason"`
	Lines   []string `json:"lines"`
}

const ChannelHeader = "X-EspBridge-Channel"

type Client struct {
	BaseURL    string
	Token      string
	CertSHA256 string
	Channel    string
	HTTP       *http.Client
	WSDialer   *websocket.Dialer
}

func (c *Client) WithChannel(channel string) *Client {
	c.Channel = strings.TrimSpace(channel)
	return c
}

func New(baseURL string, token string, certSha256 string, timeout time.Duration) *Client {
	if timeout <= 0 {
		timeout = 30 * time.Second
	}
	tlsCfg := buildPinnedTLSConfig(certSha256)
	tr := &http.Transport{
		TLSClientConfig: tlsCfg,
	}
	return &Client{
		BaseURL:    strings.TrimRight(baseURL, "/"),
		Token:      token,
		CertSHA256: strings.ToLower(strings.TrimSpace(certSha256)),
		HTTP: &http.Client{
			Transport: tr,
			Timeout:   timeout,
		},
		WSDialer: &websocket.Dialer{
			TLSClientConfig:  tlsCfg,
			HandshakeTimeout: 10 * time.Second,
		},
	}
}

func buildPinnedTLSConfig(expectedSha256 string) *tls.Config {
	pin := strings.ToLower(strings.TrimSpace(expectedSha256))
	if pin == "" {
		return &tls.Config{MinVersion: tls.VersionTLS12}
	}
	return &tls.Config{
		MinVersion:         tls.VersionTLS12,
		InsecureSkipVerify: true, // 自签名证书改由 VerifyPeerCertificate 强校验叶子证书 SHA-256 指纹
		VerifyPeerCertificate: func(rawCerts [][]byte, _ [][]*x509.Certificate) error {
			if len(rawCerts) == 0 {
				return errors.New("服务端未提供 TLS 证书")
			}
			sum := sha256.Sum256(rawCerts[0])
			actual := hex.EncodeToString(sum[:])
			if !strings.EqualFold(actual, pin) {
				return fmt.Errorf("TLS 证书指纹 Pinning 校验失败: 期望 %s, 实际 %s", pin, actual)
			}
			return nil
		},
	}
}

func (c *Client) Health(ctx context.Context) (*HealthResponse, error) {
	var out HealthResponse
	if err := c.doJSON(ctx, http.MethodGet, "/v1/health", nil, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) PairExchange(ctx context.Context, req PairExchangeRequest) (*PairExchangeResponse, error) {
	var out PairExchangeResponse
	if err := c.doJSON(ctx, http.MethodPost, "/v1/pair/exchange", req, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) NodeInfo(ctx context.Context) (*NodeInfo, error) {
	var out NodeInfo
	if err := c.doJSON(ctx, http.MethodGet, "/v1/node", nil, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) ListDevices(ctx context.Context) ([]DeviceInfo, error) {
	var out []DeviceInfo
	if err := c.doJSON(ctx, http.MethodGet, "/v1/devices", nil, &out); err != nil {
		return nil, err
	}
	return out, nil
}

func (c *Client) AcquireLease(ctx context.Context, deviceID int, ttlSec int, force bool) (*LeaseResponse, error) {
	var out LeaseResponse
	body := map[string]any{"ttlSeconds": ttlSec, "force": force}
	if err := c.doJSON(ctx, http.MethodPost, fmt.Sprintf("/v1/devices/%d/lease", deviceID), body, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) ReleaseLease(ctx context.Context, deviceID int) error {
	return c.doJSON(ctx, http.MethodDelete, fmt.Sprintf("/v1/devices/%d/lease", deviceID), nil, nil)
}

func (c *Client) ProbeDevice(ctx context.Context, deviceID int) (*ProbeResponse, error) {
	var out ProbeResponse
	if err := c.doJSON(ctx, http.MethodPost, fmt.Sprintf("/v1/devices/%d/probe", deviceID), map[string]any{}, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

func (c *Client) ReadPartitions(ctx context.Context, deviceID int) ([]PartitionEntry, error) {
	var out PartitionsResponse
	if err := c.doJSON(ctx, http.MethodGet, fmt.Sprintf("/v1/devices/%d/partitions", deviceID), nil, &out); err != nil {
		return nil, err
	}
	return out.Partitions, nil
}

// UploadBlobIfNeeded 实现 Store-and-Flash 去重秒传：先 HEAD 探测，不存在再 PUT 上传。
func (c *Client) UploadBlobIfNeeded(ctx context.Context, data []byte) (string, bool, error) {
	sum := sha256.Sum256(data)
	shaHex := hex.EncodeToString(sum[:])

	headReq, err := http.NewRequestWithContext(ctx, http.MethodHead, c.BaseURL+"/v1/blobs/"+shaHex, nil)
	if err != nil {
		return "", false, err
	}
	c.applyAuth(headReq)
	headResp, err := c.HTTP.Do(headReq)
	if err != nil {
		return "", false, exitcode.New(exitcode.NodeUnreachable, "探测固件缓存失败: "+err.Error(), "")
	}
	_ = headResp.Body.Close()
	if headResp.StatusCode == http.StatusOK {
		return shaHex, true, nil
	}
	if headResp.StatusCode == http.StatusUnauthorized || headResp.StatusCode == http.StatusForbidden {
		return "", false, exitcode.New(exitcode.AuthFailed, "鉴权失败或权限不足", "请检查 Token 或授予 full-control 权限")
	}

	putReq, err := http.NewRequestWithContext(ctx, http.MethodPut, c.BaseURL+"/v1/blobs/"+shaHex, bytes.NewReader(data))
	if err != nil {
		return "", false, err
	}
	putReq.Header.Set("Content-Type", "application/octet-stream")
	c.applyAuth(putReq)
	putResp, err := c.HTTP.Do(putReq)
	if err != nil {
		return "", false, exitcode.New(exitcode.NodeUnreachable, "上传固件失败: "+err.Error(), "")
	}
	defer putResp.Body.Close()
	if putResp.StatusCode < 200 || putResp.StatusCode >= 300 {
		return "", false, decodeHTTPError(putResp)
	}
	return shaHex, false, nil
}

func (c *Client) DownloadBlob(ctx context.Context, sha256Hex string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.BaseURL+"/v1/blobs/"+sha256Hex, nil)
	if err != nil {
		return nil, err
	}
	c.applyAuth(req)
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return nil, exitcode.New(exitcode.NodeUnreachable, "下载 Blob 失败: "+err.Error(), "")
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, decodeHTTPError(resp)
	}
	return io.ReadAll(resp.Body)
}

func (c *Client) StartFlashJob(ctx context.Context, deviceID int, reqBody FlashJobRequest) (string, error) {
	var out struct {
		JobID string `json:"jobId"`
	}
	if err := c.doJSON(ctx, http.MethodPost, fmt.Sprintf("/v1/devices/%d/flash", deviceID), reqBody, &out); err != nil {
		return "", err
	}
	return out.JobID, nil
}

func (c *Client) StreamJobEvents(ctx context.Context, jobID string, onEvent func(FlashJobStatus)) (*FlashJobStatus, error) {
	wsURL, err := c.toWSURL("/v1/jobs/" + jobID + "/events")
	if err != nil {
		return nil, err
	}
	headers := c.wsHeaders()
	conn, _, err := c.WSDialer.DialContext(ctx, wsURL, headers)
	if err != nil {
		return nil, exitcode.New(exitcode.NodeUnreachable, "订阅刷写任务事件失败: "+err.Error(), "")
	}
	defer conn.Close()

	var last *FlashJobStatus
	for {
		_, msgBytes, err := conn.ReadMessage()
		if err != nil {
			if last != nil && last.Done {
				break
			}
			return last, exitcode.New(exitcode.NodeUnreachable, "任务事件流中断: "+err.Error(), "")
		}
		var st FlashJobStatus
		if err := json.Unmarshal(msgBytes, &st); err != nil {
			continue
		}
		last = &st
		if onEvent != nil {
			onEvent(st)
		}
		if st.Done {
			break
		}
	}
	if last != nil && !last.Success {
		errMsg := "刷写失败"
		if last.Error != nil && *last.Error != "" {
			errMsg = *last.Error
		}
		code := exitcode.FlashVerifyFailed
		if strings.Contains(strings.ToUpper(last.Phase), "SYNC") || strings.Contains(strings.ToUpper(last.Phase), "RESET") {
			code = exitcode.ResetSyncFailed
		}
		return last, exitcode.New(code, errMsg, "")
	}
	return last, nil
}

func (c *Client) ResetDevice(ctx context.Context, deviceID int, mode string, dtr *bool, rts *bool) error {
	body := map[string]any{"mode": mode}
	if dtr != nil {
		body["dtr"] = *dtr
	}
	if rts != nil {
		body["rts"] = *rts
	}
	return c.doJSON(ctx, http.MethodPost, fmt.Sprintf("/v1/devices/%d/reset", deviceID), body, nil)
}

func (c *Client) EraseDevice(ctx context.Context, deviceID int, eraseAll bool, partitionLabel string, offset *int64, size *int64) error {
	body := map[string]any{"eraseAll": eraseAll}
	if partitionLabel != "" {
		body["partitionLabel"] = partitionLabel
	}
	if offset != nil {
		body["offset"] = *offset
	}
	if size != nil {
		body["size"] = *size
	}
	return c.doJSON(ctx, http.MethodPost, fmt.Sprintf("/v1/devices/%d/erase", deviceID), body, nil)
}

func (c *Client) DumpFlash(ctx context.Context, deviceID int, offset int64, size int64) ([]byte, error) {
	var resp DumpResponse
	body := map[string]any{"offset": offset, "size": size}
	if err := c.doJSON(ctx, http.MethodPost, fmt.Sprintf("/v1/devices/%d/dump", deviceID), body, &resp); err != nil {
		return nil, err
	}
	return c.DownloadBlob(ctx, resp.SHA256)
}

// MonitorSerial 非阻塞收集串口日志，支持正则匹配成功即刻返回、最大行数与超时收口。
func (c *Client) MonitorSerial(
	ctx context.Context,
	deviceID int,
	baud int,
	untilRegex string,
	maxLines int,
	timeout time.Duration,
	onLine func(string),
) (*MonitorResult, error) {
	if timeout <= 0 {
		timeout = 10 * time.Second
	}
	var re *regexp.Regexp
	if strings.TrimSpace(untilRegex) != "" {
		compiled, err := regexp.Compile(untilRegex)
		if err != nil {
			return nil, exitcode.New(exitcode.InvalidArgs, "无效正则: "+err.Error(), "")
		}
		re = compiled
	}

	path := fmt.Sprintf("/v1/devices/%d/serial", deviceID)
	if baud > 0 {
		path = fmt.Sprintf("%s?baudRate=%d", path, baud)
	}
	wsURL, err := c.toWSURL(path)
	if err != nil {
		return nil, err
	}
	headers := c.wsHeaders()
	conn, _, err := c.WSDialer.DialContext(ctx, wsURL, headers)
	if err != nil {
		return nil, exitcode.New(exitcode.NodeUnreachable, "打开串口 WebSocket 失败: "+err.Error(), "")
	}
	defer conn.Close()

	runCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()

	go func() {
		<-runCtx.Done()
		_ = conn.Close()
	}()

	var lines []string
	var partial strings.Builder
	res := &MonitorResult{Reason: "timeout"}

	appendLine := func(line string) bool {
		lines = append(lines, line)
		if onLine != nil {
			onLine(line)
		}
		if re != nil && re.MatchString(line) {
			res.Matched = true
			res.Reason = "matched_regex"
			return true
		}
		if maxLines > 0 && len(lines) >= maxLines {
			res.Reason = "max_lines"
			return true
		}
		return false
	}

	for {
		_, msgBytes, err := conn.ReadMessage()
		if err != nil {
			break
		}
		var frame SerialWsFrame
		if err := json.Unmarshal(msgBytes, &frame); err != nil {
			continue
		}
		if frame.Type == "rx" && frame.DataBase64 != "" {
			raw, err := base64.StdEncoding.DecodeString(frame.DataBase64)
			if err != nil {
				continue
			}
			partial.Write(raw)
			text := partial.String()
			for {
				idx := strings.IndexByte(text, '\n')
				if idx < 0 {
					break
				}
				line := strings.TrimRight(text[:idx], "\r")
				text = text[idx+1:]
				if appendLine(line) {
					res.Lines = lines
					return res, nil
				}
			}
			partial.Reset()
			partial.WriteString(text)
			if re != nil && partial.Len() > 0 && re.MatchString(partial.String()) {
				appendLine(partial.String())
				partial.Reset()
				res.Lines = lines
				return res, nil
			}
		}
	}

	if partial.Len() > 0 {
		appendLine(partial.String())
	}
	res.Lines = lines
	if re != nil && !res.Matched && runCtx.Err() == context.DeadlineExceeded {
		return res, exitcode.New(exitcode.Timeout, "等待匹配串口输出超时", "")
	}
	return res, nil
}

// SendAndExpect 向串口发送指定字节流，并可选等待匹配期望响应。
func (c *Client) SendAndExpect(
	ctx context.Context,
	deviceID int,
	baud int,
	payload []byte,
	expectRegex string,
	timeout time.Duration,
) (*MonitorResult, error) {
	if timeout <= 0 {
		timeout = 3 * time.Second
	}
	var re *regexp.Regexp
	if strings.TrimSpace(expectRegex) != "" {
		compiled, err := regexp.Compile(expectRegex)
		if err != nil {
			return nil, exitcode.New(exitcode.InvalidArgs, "无效正则: "+err.Error(), "")
		}
		re = compiled
	}

	path := fmt.Sprintf("/v1/devices/%d/serial", deviceID)
	if baud > 0 {
		path = fmt.Sprintf("%s?baudRate=%d", path, baud)
	}
	wsURL, err := c.toWSURL(path)
	if err != nil {
		return nil, err
	}
	headers := c.wsHeaders()
	conn, _, err := c.WSDialer.DialContext(ctx, wsURL, headers)
	if err != nil {
		return nil, exitcode.New(exitcode.NodeUnreachable, "打开串口 WebSocket 失败: "+err.Error(), "")
	}
	defer conn.Close()

	txFrame := SerialWsFrame{
		Type:       "tx",
		DataBase64: base64.StdEncoding.EncodeToString(payload),
	}
	if err := conn.WriteJSON(txFrame); err != nil {
		return nil, exitcode.New(exitcode.NodeUnreachable, "发送串口数据失败: "+err.Error(), "")
	}

	if re == nil {
		return &MonitorResult{Matched: true, Reason: "sent"}, nil
	}

	runCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	go func() {
		<-runCtx.Done()
		_ = conn.Close()
	}()

	var lines []string
	var buf strings.Builder
	for {
		_, msgBytes, err := conn.ReadMessage()
		if err != nil {
			break
		}
		var frame SerialWsFrame
		if err := json.Unmarshal(msgBytes, &frame); err != nil {
			continue
		}
		if frame.Type == "rx" && frame.DataBase64 != "" {
			raw, err := base64.StdEncoding.DecodeString(frame.DataBase64)
			if err != nil {
				continue
			}
			buf.Write(raw)
			if re.MatchString(buf.String()) {
				lines = strings.Split(strings.ReplaceAll(buf.String(), "\r\n", "\n"), "\n")
				return &MonitorResult{Matched: true, Reason: "matched_expect", Lines: lines}, nil
			}
		}
	}
	if buf.Len() > 0 {
		lines = strings.Split(strings.ReplaceAll(buf.String(), "\r\n", "\n"), "\n")
	}
	return &MonitorResult{Matched: false, Reason: "timeout", Lines: lines},
		exitcode.New(exitcode.Timeout, "等待期望串口响应超时", "")
}

// SerialSession 封装可复用的持久双向 WebSocket 串口流会话，供 TUI 终端面板持续收发使用。
type SerialSession struct {
	conn    *websocket.Conn
	writeMu sync.Mutex
	closed  bool
}

// OpenSerialSession 打开到目标 ESP32 串口设备的长连接 WebSocket 会话。
func (c *Client) OpenSerialSession(ctx context.Context, deviceID int, baud int) (*SerialSession, error) {
	path := fmt.Sprintf("/v1/devices/%d/serial", deviceID)
	if baud > 0 {
		path = fmt.Sprintf("%s?baudRate=%d", path, baud)
	}
	wsURL, err := c.toWSURL(path)
	if err != nil {
		return nil, err
	}
	headers := c.wsHeaders()
	conn, _, err := c.WSDialer.DialContext(ctx, wsURL, headers)
	if err != nil {
		return nil, exitcode.New(exitcode.NodeUnreachable, "打开串口 WebSocket 失败: "+err.Error(), "")
	}
	return &SerialSession{conn: conn}, nil
}

// ReadLoop 持续从串口 WebSocket 读取下行字节流并通过回调通知调用方，直至断开或 ctx 取消。
func (s *SerialSession) ReadLoop(ctx context.Context, onRx func([]byte)) error {
	go func() {
		<-ctx.Done()
		_ = s.Close()
	}()
	for {
		_, msgBytes, err := s.conn.ReadMessage()
		if err != nil {
			if ctx.Err() != nil || s.closed {
				return nil
			}
			return err
		}
		var frame SerialWsFrame
		if err := json.Unmarshal(msgBytes, &frame); err != nil {
			continue
		}
		if frame.Type == "rx" && frame.DataBase64 != "" {
			raw, err := base64.StdEncoding.DecodeString(frame.DataBase64)
			if err != nil {
				continue
			}
			if len(raw) > 0 && onRx != nil {
				onRx(raw)
			}
		}
	}
}

// Send 线程安全地向串口发送原始字节流。
func (s *SerialSession) Send(data []byte) error {
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	if s.closed {
		return errors.New("串口会话已关闭")
	}
	frame := SerialWsFrame{
		Type:       "tx",
		DataBase64: base64.StdEncoding.EncodeToString(data),
	}
	return s.conn.WriteJSON(frame)
}

// SetControl 线程安全地向串口通道下发波特率及 DTR/RTS 电平控制指令。
func (s *SerialSession) SetControl(baudRate *int, dtr *bool, rts *bool) error {
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	if s.closed {
		return errors.New("串口会话已关闭")
	}
	frame := SerialWsFrame{
		Type:     "control",
		BaudRate: baudRate,
		DTR:      dtr,
		RTS:      rts,
	}
	return s.conn.WriteJSON(frame)
}

// Close 关闭底层 WebSocket 连接。
func (s *SerialSession) Close() error {
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	if s.closed {
		return nil
	}
	s.closed = true
	return s.conn.Close()
}

func (c *Client) doJSON(ctx context.Context, method string, path string, reqBody any, respOut any) error {
	var bodyReader io.Reader
	if reqBody != nil {
		raw, err := json.Marshal(reqBody)
		if err != nil {
			return err
		}
		bodyReader = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, c.BaseURL+path, bodyReader)
	if err != nil {
		return err
	}
	if reqBody != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	c.applyAuth(req)

	resp, err := c.HTTP.Do(req)
	if err != nil {
		return exitcode.New(exitcode.NodeUnreachable, "无法连接 Android 转接节点: "+err.Error(), "")
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return decodeHTTPError(resp)
	}
	if respOut != nil {
		if err := json.NewDecoder(resp.Body).Decode(respOut); err != nil {
			return err
		}
	}
	return nil
}

func (c *Client) applyAuth(req *http.Request) {
	if c.Token != "" {
		req.Header.Set("Authorization", "Bearer "+c.Token)
	}
	if ch := strings.TrimSpace(c.Channel); ch != "" {
		req.Header.Set(ChannelHeader, ch)
	}
}

func (c *Client) wsHeaders() http.Header {
	headers := http.Header{}
	if c.Token != "" {
		headers.Set("Authorization", "Bearer "+c.Token)
	}
	if ch := strings.TrimSpace(c.Channel); ch != "" {
		headers.Set(ChannelHeader, ch)
	}
	return headers
}

func (c *Client) toWSURL(path string) (string, error) {
	u, err := url.Parse(c.BaseURL + path)
	if err != nil {
		return "", err
	}
	switch u.Scheme {
	case "https":
		u.Scheme = "wss"
	case "http":
		u.Scheme = "ws"
	}
	return u.String(), nil
}

func decodeHTTPError(resp *http.Response) error {
	raw, _ := io.ReadAll(resp.Body)
	var apiErr APIError
	_ = json.Unmarshal(raw, &apiErr)
	msg := apiErr.Message
	if msg == "" {
		msg = strings.TrimSpace(string(raw))
	}
	if msg == "" {
		msg = resp.Status
	}

	switch apiErr.Code {
	case "UNAUTHORIZED", "FORBIDDEN":
		return exitcode.New(exitcode.AuthFailed, msg, "请确认配对 Token 或授予 full-control 权限")
	case "DEVICE_LOCKED":
		return exitcode.New(exitcode.DeviceLocked, msg, "可使用 --force 接管租约")
	case "NO_DEVICE":
		return exitcode.New(exitcode.NoUsbDevice, msg, "请检查 Android 端 USB 连接与权限弹窗")
	case "BAD_REQUEST":
		return exitcode.New(exitcode.InvalidArgs, msg, "")
	}
	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
		return exitcode.New(exitcode.AuthFailed, msg, "")
	}
	if resp.StatusCode == http.StatusConflict {
		return exitcode.New(exitcode.DeviceLocked, msg, "")
	}
	if resp.StatusCode == http.StatusNotFound {
		return exitcode.New(exitcode.NoUsbDevice, msg, "")
	}
	return exitcode.New(exitcode.NodeUnreachable, msg, "")
}
