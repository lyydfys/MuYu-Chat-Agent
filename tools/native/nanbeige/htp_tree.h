#pragma once
#include <math.h>
#include <stdint.h>

#include "htp_dims.h"

// Include the pending token in both the proposal width and delivered count.
// A short successful block expands again, a weak block halves the next one.
static int next_width(int width,int delivered,int proposals,int repairs) {
    // A repair signals unstable logits. Keep a single graph shape for the
    // rest of that request, including the first round after rebuilding KV.
    if(repairs || proposals<4) return WIDTH;
    if(delivered<=width/2) return width>4?width/2:4;
    if(delivered>=width-1) return WIDTH;
    return width;
}

// count includes the pending input token. Never rewind the initial greedy
// prefix or tokens already reconstructed by a previous single-step repair.
static int repair_start(int count,int accepted,int floor_count) {
    int start=count+accepted-2*WIDTH;
    return start>floor_count?start:floor_count;
}
typedef struct {
    int token,parent,depth,rank;
    double cost;
    int branches[WIDTH],count;
} Node;

// Each leaf owns a sequence. The root and interior nodes belong to all
// descendant leaves, so siblings cannot attend to one another.
static int branches(Node *nodes,int n) {
    int leaves=0;
    for(int i=n-1;i>=0;i--) {
        if(nodes[i].count) continue;
        for(int j=i;j>=0;j=nodes[j].parent)
            nodes[j].branches[nodes[j].count++]=leaves;
        leaves++;
    }
    return leaves;
}

typedef struct { float scale,penalty; } Calibration;

static int propose(Node *nodes,int anchor,const float *lattice,int budget,int linear,
                   const Calibration *cal) {
    Node queue[WIDTH*K];
    int used=0;
    nodes[0]=(Node){.token=anchor,.parent=-1};
    for(int i=1;i<budget;i++) {
        const Node parent=nodes[i-1];
        if(parent.token!=EOS && parent.depth<7) {
            const float *row=lattice+(parent.depth+1)*DIM;
            const float *scores=row+K+K*parent.rank;
            double scale=cal?cal[parent.depth].scale:1;
            double penalty=cal?cal[parent.depth].penalty:0;
            double peak=-INFINITY,sum=0;
            for(int k=0;k<K;k++) {
                if(!isfinite(scores[k]) || !(row[k]>=0 && row[k]<VOCAB) || (int)row[k]!=row[k]) return -1;
                peak=fmax(peak,scores[k]);
            }
            for(int k=0;k<K;k++) sum+=exp((scores[k]-peak)*scale);
            for(int k=0;k<K;k++) {
                if(linear && scores[k]!=peak) continue;
                queue[used++]=(Node){.token=(int)row[k],.parent=i-1,.depth=parent.depth+1,
                    .rank=k,.cost=parent.cost+log(sum)+(peak-scores[k])*scale+penalty};
                if(linear) break;
            }
        }
        if(!used) return i;
        int best=0;
        for(int j=1;j<used;j++) if(queue[j].cost<queue[best].cost) best=j;
        nodes[i]=queue[best];
        queue[best]=queue[--used];
    }
    return budget;
}

static int child(const Node *nodes,int n,int parent,int token) {
    for(int j=parent+1;j<n;j++)
        if(nodes[j].parent==parent && nodes[j].token==token) return j;
    return -1;
}
