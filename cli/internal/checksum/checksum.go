package checksum

import (
	"encoding/hex"
	"fmt"
	"strings"
)

func ParseHex(input string) ([]byte, error) {
	s := strings.ReplaceAll(input, "0x", "")
	s = strings.ReplaceAll(s, "0X", "")
	replacer := strings.NewReplacer(" ", "", ":", "", ",", "", "-", "", "_", "", "\n", "", "\r", "", "\t", "")
	s = replacer.Replace(s)
	if s == "" {
		return nil, nil
	}
	if len(s)%2 != 0 {
		return nil, fmt.Errorf("HEX 长度必须为偶数，当前 %d", len(s))
	}
	return hex.DecodeString(s)
}

func FormatHex(data []byte) string {
	parts := make([]string, len(data))
	for i, b := range data {
		parts[i] = fmt.Sprintf("%02X", b)
	}
	return strings.Join(parts, " ")
}

func Compute(alg string, data []byte) ([]byte, error) {
	switch strings.ToLower(strings.TrimSpace(alg)) {
	case "", "none":
		return nil, nil
	case "xor":
		var acc byte
		for _, b := range data {
			acc ^= b
		}
		return []byte{acc}, nil
	case "sum8":
		var acc byte
		for _, b := range data {
			acc += b
		}
		return []byte{acc}, nil
	case "crc8":
		var crc byte
		for _, b := range data {
			crc ^= b
			for i := 0; i < 8; i++ {
				if (crc & 0x80) != 0 {
					crc = (crc << 1) ^ 0x07
				} else {
					crc <<= 1
				}
			}
		}
		return []byte{crc}, nil
	case "crc16-modbus":
		var crc uint16 = 0xFFFF
		for _, b := range data {
			crc ^= uint16(b)
			for i := 0; i < 8; i++ {
				if (crc & 0x0001) != 0 {
					crc = (crc >> 1) ^ 0xA001
				} else {
					crc >>= 1
				}
			}
		}
		return []byte{byte(crc & 0xFF), byte((crc >> 8) & 0xFF)}, nil
	default:
		return nil, fmt.Errorf("不支持的校验算法: %s", alg)
	}
}
