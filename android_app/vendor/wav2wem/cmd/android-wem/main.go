// SPDX-License-Identifier: GPL-2.0-or-later
// Separate command-line process: aoTuV Ogg input, validated Wwise output.
package main
import ("fmt"; "os"; wem "github.com/pas2k/wav2wem")
func main(){
 if len(os.Args)!=3 {fmt.Fprintln(os.Stderr,"usage: android-wem input.ogg output.wem");os.Exit(2)}
 input,err:=os.ReadFile(os.Args[1]);if err!=nil{fmt.Fprintln(os.Stderr,err);os.Exit(1)}
 output,err:=wem.BuildWem(input,wem.Options{IncludeHash:true});if err==nil{err=os.WriteFile(os.Args[2],output,0600)}
 if err!=nil {fmt.Fprintln(os.Stderr,err);os.Exit(1)}
}
