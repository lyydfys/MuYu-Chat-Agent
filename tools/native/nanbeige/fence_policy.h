#pragma once
#include <stdbool.h>

// Only committed bytes advance the recognizer. An opening fence may span tokens.
// A closing run is tentative until the remainder of the line is whitespace.
typedef struct {
    char marker,run;
    int width,length,spaces,entered,exited;
    bool body,closing,opening;
    int trials,delivered,pauses,cooldown,retries;
} FencePolicy;

static bool drafting(const FencePolicy *f) {
    return f->marker && !f->closing && !f->cooldown;
}

static void observe_window(FencePolicy *f,int delivered) {
    f->delivered+=delivered;
    if(++f->trials==4) {
        if(f->delivered<12) {
            f->cooldown=12;
            f->pauses++;
        }
        f->trials=f->delivered=0;
    }
}

static void advance_plain(FencePolicy *f) {
    if(f->marker && !f->closing && f->cooldown && --f->cooldown==0) f->retries++;
}

static void fence_bytes(FencePolicy *f,const char *bytes,int n) {
    for(int i=0;i<n;i++) {
        char c=bytes[i];
        if(c=='\n' || c=='\r') {
            if(f->closing) {
                f->marker=0;
                f->exited++;
            }
            f->body=f->closing=f->opening=false;
            f->spaces=f->length=0;
            f->run=0;
            continue;
        }
        if(f->body) continue;
        if(!f->run && c==' ' && f->spaces<3) {
            f->spaces++;
            continue;
        }
        if(!f->run && (c=='`' || c=='~')) f->run=c;
        if(c==f->run && f->run) {
            f->length++;
            if(!f->marker && f->length==3) {
                f->marker=c;
                f->width=3;
                f->entered++;
                f->cooldown=0;
                f->trials=f->delivered=0;
                f->opening=true;
            } else if(f->opening) f->width=f->length;
            else if(f->marker==c && f->length>=f->width) f->closing=true;
        } else if(!f->closing || (c!=' ' && c!='\t')) {
            f->closing=false;
            f->body=true;
        }
    }
}
