package idf

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
)

type FlashFile struct {
	Offset int64
	Path   string
	Label  string
}

type FlashSettings struct {
	FlashMode string `json:"flash_mode"`
	FlashFreq string `json:"flash_freq"`
	FlashSize string `json:"flash_size"`
}

type ExtraArgs struct {
	Before string `json:"before"`
	After  string `json:"after"`
	Stub   *bool  `json:"stub"`
	Chip   string `json:"chip"`
}

type rawFlasherArgs struct {
	FlashSettings FlashSettings     `json:"flash_settings"`
	FlashFiles    map[string]string `json:"flash_files"`
	ExtraArgs     ExtraArgs         `json:"extra_esptool_args"`
}

type Manifest struct {
	Chip     string
	Settings FlashSettings
	Extra    ExtraArgs
	Files    []FlashFile
}

func ParseBuildDir(buildDir string) (*Manifest, error) {
	argsPath := filepath.Join(buildDir, "flasher_args.json")
	rawBytes, err := os.ReadFile(argsPath)
	if err != nil {
		return nil, fmt.Errorf("读取 %s 失败: %w", argsPath, err)
	}
	var parsed rawFlasherArgs
	if err := json.Unmarshal(rawBytes, &parsed); err != nil {
		return nil, fmt.Errorf("解析 flasher_args.json 失败: %w", err)
	}
	if len(parsed.FlashFiles) == 0 {
		return nil, fmt.Errorf("flasher_args.json 中未包含 flash_files")
	}

	files := make([]FlashFile, 0, len(parsed.FlashFiles))
	for offStr, rel := range parsed.FlashFiles {
		off, err := ParseOffset(offStr)
		if err != nil {
			return nil, fmt.Errorf("非法偏移 %s: %w", offStr, err)
		}
		absPath := rel
		if !filepath.IsAbs(absPath) {
			absPath = filepath.Join(buildDir, filepath.FromSlash(rel))
		}
		if _, err := os.Stat(absPath); err != nil {
			return nil, fmt.Errorf("缺少分区文件 %s: %w", absPath, err)
		}
		files = append(files, FlashFile{
			Offset: off,
			Path:   absPath,
			Label:  filepath.Base(rel),
		})
	}
	sort.Slice(files, func(i, j int) bool { return files[i].Offset < files[j].Offset })

	return &Manifest{
		Chip:     parsed.ExtraArgs.Chip,
		Settings: parsed.FlashSettings,
		Extra:    parsed.ExtraArgs,
		Files:    files,
	}, nil
}

func ParseOffset(s string) (int64, error) {
	clean := strings.TrimSpace(strings.ToLower(s))
	if strings.HasPrefix(clean, "0x") {
		return strconv.ParseInt(strings.TrimPrefix(clean, "0x"), 16, 64)
	}
	return strconv.ParseInt(clean, 10, 64)
}
