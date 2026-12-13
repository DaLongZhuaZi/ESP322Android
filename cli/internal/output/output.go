// Package output 提供统一的 --json / --ndjson / 文本输出渲染器。
package output

import (
	"encoding/json"
	"fmt"
	"io"
)

type Mode int

const (
	ModeText Mode = iota
	ModeJSON
	ModeNDJSON
)

type Writer struct {
	Out  io.Writer
	Mode Mode
}

func (w *Writer) PrintJSON(v any) error {
	enc := json.NewEncoder(w.Out)
	if w.Mode == ModeJSON {
		enc.SetIndent("", "  ")
	}
	return enc.Encode(v)
}

func (w *Writer) PrintLine(format string, args ...any) {
	if len(args) == 0 {
		_, _ = fmt.Fprintln(w.Out, format)
		return
	}
	_, _ = fmt.Fprintf(w.Out, format+"\n", args...)
}
