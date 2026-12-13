package main

import (
	"os"

	"github.com/esp32android/toolkit/cli/internal/cmd"
)

func main() {
	os.Exit(cmd.Execute())
}
