public final class DraftGuardTest {
    public static void main(String[] args) {
        DraftGuard guard=new DraftGuard();
        for (int i=0;i<5;i++) assert guard.keepDraft(1);
        assert !guard.keepDraft(2);
        assert !guard.keepDraft(8);
        guard=new DraftGuard();
        for (int i=0;i<6;i++) assert guard.keepDraft(i==0?3:1);
        for (int i=0;i<5;i++) assert guard.keepDraft(1);
        assert !guard.keepDraft(1);
    }
}
