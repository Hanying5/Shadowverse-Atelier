// SPDX-License-Identifier: GPL-2.0-or-later
// Android adaptation: codebooks only; no embedded Windows executables.
package wav2wem
import (_ "embed"; "sync")
//go:embed assets/packed_codebooks_aoTuV_603.bin
var codebooksData []byte
var libOnce sync.Once
var libInst *codebookLibrary
func library() *codebookLibrary { libOnce.Do(func(){libInst=newCodebookLibrary(codebooksData)}); return libInst }
