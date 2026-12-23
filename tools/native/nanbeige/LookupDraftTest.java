import java.util.Arrays;

public final class LookupDraftTest {
    public static void main(String[] args) {
        int[] block=new int[4];
        int[] history={7,8,9,10,11,7,8,999};
        assert LookupDraft.propose(history,7,block)==3;
        assert Arrays.equals(block,new int[]{8,9,10,11});
        assert LookupDraft.propose(history,5,block)==0;
        assert LookupDraft.propose(history,7,block)==3;
        for (int mismatch=0;mismatch<=3;mismatch++) {
            int[] prediction={9,10,11,12};
            prediction[mismatch]=0;
            for (int remaining=1;remaining<=4;remaining++)
                assert LookupDraft.commit(block,3,prediction,remaining)==Math.min(mismatch+1,remaining);
        }
        assert LookupDraft.commit(block,0,new int[]{9,10,11,12},4)==1;
        assert LookupDraft.commit(new int[]{7,9,166101,8},3,new int[]{9,166101,8,7},4)==2;
        int[] seq={99,152367,101,102,99,152375,101,102};
        assert LookupDraft.propose(seq,seq.length,block)==3;
        assert Arrays.equals(block,new int[]{102,99,152385,101});
        assert LookupDraft.periodic(new int[]{10,11,12,10,11,13},6,block)==0;
        assert LookupDraft.periodic(new int[]{10,11,152411,10,11,152398},6,block)==0;
        float[] mask=new float[24*128];
        for (int pos=0;pos<=124;pos++) {
            LookupDraft.mask(mask,pos);
            for (int r=0;r<24;r++) for (int j=0;j<128;j++)
                assert mask[r*128+j]==(j<pos || (j>=124 && j-124<=r/6) ? 0 : -10000);
        }
        System.out.println("PASS lookup, rejection, EOS, budget and all legal causal masks");
    }
}
