#include "htp_mlp.h"
#include <assert.h>
#include <stdlib.h>

int main(int argc,char **argv) {
    assert(argc==3);
    Mlp *m=malloc(sizeof(*m));
    assert(m && mlp_load(m,argv[1]));
    FILE *f=fopen(argv[2],"rb");
    assert(f);
    int token,n=0;
    float x[2*DIM];
    while(fread(&token,sizeof(token),1,f)==1) {
        assert(fread(x,sizeof(float),2*DIM,f)==2*DIM);
        int guess[MLP_D],expected[MLP_D];
        float confidence[MLP_D];
        assert(fread(expected,sizeof(int),MLP_D,f)==MLP_D);
        int len=mlp_guess(m,x,x+DIM,token,guess,confidence);
        assert(len>=0 && len<=MLP_D);
        for(int j=0;j<len;j++) {
            assert(guess[j]==expected[j]);
            assert(confidence[j]>0 && confidence[j]<=1);
        }
        if(len<MLP_D && (!len || guess[len-1]!=EOS)) assert(expected[len]==-1);
        n++;
    }
    assert(feof(f) && !ferror(f) && n>=32);
    fclose(f);
    free(m);
    printf("MLP parity PASS %d rows\n",n);
}

