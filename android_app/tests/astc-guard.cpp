#include <cstdio>
#include <cstring>
#include <cstdint>
#include <sys/mman.h>
#include <unistd.h>
#include <sys/wait.h>
#include <vector>
#include "../vendor/texture-decoder/astc.cpp"
int main(int argc,char** argv){
 size_t page=sysconf(_SC_PAGESIZE);uint8_t* memory=(uint8_t*)mmap(nullptr,page*2,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);if(memory==MAP_FAILED||mprotect(memory+page,page,PROT_NONE))return 9;uint8_t* block=memory+page-16;memset(block,0xff,16);
 if(getbits(block,127,1)!=1||getbits(block,120,8)!=255||getbits64(block,64,64)!=UINT64_MAX)return 2;puts("PASS last-byte reads at inaccessible page boundary");
 uint32_t output[144];memset(block,0,16);block[0]=0xfc;block[1]=1;block[9]=19;block[11]=83;block[13]=149;block[15]=255;
 if(!decode_astc(block,12,12,12,12,output))return 3;for(int i=1;i<144;i++)if(output[i]!=output[0])return 4;puts("PASS valid ASTC constant-color block");
 unsigned state=0x391f83;int rejected=0,accepted=0;
 for(int n=0;n<100000;n++){for(int k=0;k<16;k++){state^=state<<13;state^=state>>17;state^=state<<5;block[k]=state;}int size=4+n%9;if(decode_astc(block,size,size,size,size,output))accepted++;else rejected++;}
 printf("PASS 100000 guarded random blocks accepted=%d rejected=%d\n",accepted,rejected);
 munmap(memory,page*2);return 0;
}
