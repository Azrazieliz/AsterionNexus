#include "asterion.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
int main(int argc,char **argv){
    if(argc!=2 || ast_abi_version()!=1)return 1;
    AstBuffer b=ast_open((const uint8_t *)argv[1],strlen(argv[1]));
    if(b.status || b.len>=128)return 2;
    char json[128]={0};
    memcpy(json,b.data,b.len); ast_free(b.data,b.len);
    char *start=strchr(json,':');
    if(!start)return 3;
    uint64_t id=strtoull(start+1,NULL,10);
    b=ast_frame(id,320,240);
    if(b.status || b.len!=320*240*4)return 4;
    ast_free(b.data,b.len); ast_close(id);
    return 0;
}
