package mcp

import (
	"bytes"
	"crypto/subtle"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"time"
)

// isLoopbackHost 检查主机名或 IP 是否属于本地环回接口（防 DNS Rebinding）。
func isLoopbackHost(hostPort string) bool {
	host := strings.TrimSpace(hostPort)
	if host == "" {
		return false
	}
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	} else {
		host = strings.TrimPrefix(strings.TrimSuffix(host, "]"), "[")
	}
	if strings.EqualFold(host, "localhost") {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

func isOriginAllowed(origin string) bool {
	o := strings.TrimSpace(origin)
	if o == "" {
		return true
	}
	u, err := url.Parse(o)
	if err == nil && (u.Scheme == "http" || u.Scheme == "https") && isLoopbackHost(u.Host) {
		return true
	}
	if extra := strings.TrimSpace(os.Getenv("ESPBRIDGE_MCP_ALLOWED_ORIGINS")); extra != "" {
		for _, item := range strings.Split(extra, ",") {
			if strings.EqualFold(strings.TrimSpace(item), o) {
				return true
			}
		}
	}
	return false
}

// NewHTTPHandler 构造符合 MCP Streamable HTTP 规范的处理器，内置 Origin/Host 防 DNS Rebinding 校验与可选 Bearer 鉴权。
func NewHTTPHandler(defaultNode string, via string) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/health", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]any{
			"status":  "ok",
			"service": "espbridge-mcp",
			"version": ServerVersion,
		})
	})

	mux.HandleFunc("/mcp", func(w http.ResponseWriter, r *http.Request) {
		origin := r.Header.Get("Origin")
		if !isOriginAllowed(origin) {
			writeRPCJSON(w, http.StatusForbidden, rpcResponse{
				JSONRPC: "2.0",
				Error:   &rpcError{Code: -32003, Message: "Origin rejected: only localhost/loopback origins allowed"},
			})
			return
		}
		if r.Host != "" && !isLoopbackHost(r.Host) && strings.TrimSpace(os.Getenv("ESPBRIDGE_MCP_ALLOW_REMOTE_HOST")) != "true" {
			writeRPCJSON(w, http.StatusForbidden, rpcResponse{
				JSONRPC: "2.0",
				Error:   &rpcError{Code: -32003, Message: "Host rejected: loopback Host required"},
			})
			return
		}
		if origin != "" {
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Set("Vary", "Origin")
		}
		if r.Method == http.MethodOptions {
			w.Header().Set("Access-Control-Allow-Methods", "POST, OPTIONS")
			w.Header().Set("Access-Control-Allow-Headers", "Content-Type, Authorization")
			w.WriteHeader(http.StatusNoContent)
			return
		}

		if expectedTok := strings.TrimSpace(os.Getenv("ESPBRIDGE_MCP_TOKEN")); expectedTok != "" {
			got := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
			if subtle.ConstantTimeCompare([]byte(got), []byte(expectedTok)) != 1 {
				writeRPCJSON(w, http.StatusUnauthorized, rpcResponse{
					JSONRPC: "2.0",
					Error:   &rpcError{Code: -32001, Message: "Unauthorized: valid Bearer token required"},
				})
				return
			}
		}

		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		body, err := io.ReadAll(io.LimitReader(r.Body, 4*1024*1024))
		if err != nil {
			http.Error(w, "read error", http.StatusBadRequest)
			return
		}
		trimmed := bytes.TrimSpace(body)
		if len(trimmed) == 0 {
			writeRPCJSON(w, http.StatusBadRequest, rpcResponse{
				JSONRPC: "2.0",
				Error:   &rpcError{Code: -32700, Message: "空请求体"},
			})
			return
		}

		if strings.HasPrefix(string(trimmed), "[") {
			var reqs []rpcRequest
			if err := json.Unmarshal(trimmed, &reqs); err != nil {
				writeRPCJSON(w, http.StatusBadRequest, rpcResponse{
					JSONRPC: "2.0",
					Error:   &rpcError{Code: -32700, Message: "JSON 批量请求解析失败"},
				})
				return
			}
			var resps []rpcResponse
			for _, req := range reqs {
				if len(req.ID) == 0 || string(req.ID) == "null" {
					continue
				}
				resps = append(resps, handleRPC(req, defaultNode, via))
			}
			if len(resps) == 0 {
				w.WriteHeader(http.StatusAccepted)
				return
			}
			writeRPCJSON(w, http.StatusOK, resps)
			return
		}

		var req rpcRequest
		if err := json.Unmarshal(trimmed, &req); err != nil {
			writeRPCJSON(w, http.StatusBadRequest, rpcResponse{
				JSONRPC: "2.0",
				Error:   &rpcError{Code: -32700, Message: "JSON 解析失败"},
			})
			return
		}
		if len(req.ID) == 0 || string(req.ID) == "null" {
			w.WriteHeader(http.StatusAccepted)
			return
		}
		writeRPCJSON(w, http.StatusOK, handleRPC(req, defaultNode, via))
	})
	return mux
}

func writeRPCJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

// ServeHTTP 启动 MCP Streamable HTTP 服务端，供支持 HTTP 传输的 Agent 客户端直连。
func ServeHTTP(addr string, defaultNode string, via string) error {
	srv := &http.Server{
		Addr:              addr,
		Handler:           NewHTTPHandler(defaultNode, via),
		ReadHeaderTimeout: 10 * time.Second,
	}
	return srv.ListenAndServe()
}
