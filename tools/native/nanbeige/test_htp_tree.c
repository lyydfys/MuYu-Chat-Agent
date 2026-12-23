#include "htp_tree.h"
#include <assert.h>
#include <stdio.h>

int main(void) {
    assert(next_width(8,1,3,0)==8);
    assert(next_width(8,1,4,0)==4);
    assert(next_width(8,4,4,0)==4);
    assert(next_width(4,1,5,0)==4);
    assert(next_width(4,3,5,0)==8);
    assert(next_width(8,7,6,0)==8);
    assert(next_width(4,0,5,1)==8);
    assert(next_width(8,1,6,1)==8);
    for(int count=16;count<1024;count++) {
        for(int accepted=0;accepted<WIDTH;accepted++) {
            int start=repair_start(count,accepted,16);
            assert(start>=16 && start<=count);
            assert(count+accepted-start<=2*WIDTH);
            assert(repair_start(count,accepted,count)==count);
        }
    }
    assert(repair_start(43,0,16)==27);
    assert(repair_start(165,2,44)==151);
    static float x[WIDTH][DIM];
    for(int i=1;i<WIDTH;i++) {
        for(int j=0;j<K;j++) {
            x[i][j]=i*100+j;
            for(int prev=0;prev<K;prev++) {
                x[i][K+prev*K+j]=j==prev?0:-20;
            }
        }
    }
    x[1][K+1]=0;
    Node nodes[WIDTH];
    assert(propose(nodes,9,x[0],WIDTH,0,NULL)==WIDTH);
    int leaves=branches(nodes,WIDTH);
    assert(leaves==2 && nodes[0].count==2);
    int a=child(nodes,WIDTH,0,100),b=child(nodes,WIDTH,0,101);
    assert(a>0 && b>0 && nodes[a].branches[0]!=nodes[b].branches[0]);
    assert(child(nodes,WIDTH,a,200)>0 && child(nodes,WIDTH,b,201)>0);
    assert(child(nodes,WIDTH,a,201)==-1);
    assert(propose(nodes,9,x[0],WIDTH,1,NULL)==WIDTH);
    assert(branches(nodes,WIDTH)==1 && nodes[7].depth==7);
    assert(propose(nodes,9,x[0],2,0,NULL)==2);
    Calibration cal[WIDTH-1];
    for(int i=0;i<WIDTH-1;i++) cal[i]=(Calibration){1,0.5f};
    double cost=nodes[1].cost;
    assert(propose(nodes,9,x[0],2,0,cal)==2);
    assert(fabs(nodes[1].cost-cost-0.5)<1e-6);
    x[1][K]=NAN;
    assert(propose(nodes,9,x[0],2,0,NULL)==-1);
    puts("tree path and isolation checks passed");
}
