#include "fence_policy.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

static void send(FencePolicy *f,const char *text) {
    fence_bytes(f,text,(int)strlen(text));
}

int main(void) {
    FencePolicy f={0};
    send(&f,"inline ``` code\n    ```\n ``");
    assert(!drafting(&f));
    send(&f,"`python\r\nprint('```')\n");
    assert(drafting(&f) && f.entered==1);
    send(&f,"```text\n~~~\n");
    assert(drafting(&f));
    for(int i=0;i<4;i++) observe_window(&f,2);
    assert(!drafting(&f) && f.pauses==1);
    for(int i=0;i<11;i++) advance_plain(&f);
    assert(!drafting(&f));
    advance_plain(&f);
    assert(drafting(&f) && f.retries==1);
    send(&f,"```  \nplain\n~~~~js\n~~~\n");
    assert(drafting(&f) && f.entered==2 && f.exited==1);
    for(int i=0;i<4;i++) observe_window(&f,3);
    assert(drafting(&f));
    send(&f,"~~~~");
    assert(!drafting(&f));
    send(&f,"\nplain");
    assert(!drafting(&f) && f.exited==2);
    puts("fence policy PASS");
}
