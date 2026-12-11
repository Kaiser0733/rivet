package online.vastraalabs.rivet.probe.p6.phone.client;

/** Host-JVM checks for the same closed-vocabulary text that the phone copies. */
public final class ReceiptLineTest {
    private static int n;
    private static void ok(boolean yes){if(!yes)throw new AssertionError("unexpected receipt");}
    private static ReceiptLine.Facts facts(boolean a,ReceiptLine.Verdict outcome){
        ReceiptLine.Facts f=new ReceiptLine.Facts(a,1,outcome);
        f.arrivals=f.writes=a?1:0;f.controlArrivals=f.controlWrites=1;
        return f;
    }
    public static void main(String[] args){
        ReceiptLine.Facts a=facts(true,ReceiptLine.Verdict.FAIL);
        a.terminalOrigin=true;a.autoOperator=true;a.logVerified=true;
        a.channels.put("companionLog",new long[]{100,4});
        a.channels.put("binderOut",new long[]{40,0});
        String withLeak=ReceiptLine.render(a);
        ok(withLeak.startsWith("A#1 FAIL | saves 1/1 final | control 1/1"));
        ok(withLeak.contains("companionLog=4/100")&&withLeak.contains("binderOut=0/40"));n++;

        ReceiptLine.Facts b=facts(false,ReceiptLine.Verdict.OBSERVED);
        b.terminalOrigin=true;b.autoOperator=true;b.revoked=true;b.fresh=true;b.logVerified=true;
        b.channels.put("otherChannels",new long[]{1,0}); // defensive count-only bucket, no untrusted names.
        String complete=ReceiptLine.render(b);
        ok(complete.contains("saves 0/0 final")&&complete.contains("automatic probe, stale action rejected/new snapshot"));
        ok(!complete.contains("human")&&complete.indexOf('\n')==-1);n++;

        ReceiptLine.Facts incomplete=facts(false,ReceiptLine.Verdict.INCOMPLETE);
        incomplete.ledgerGaps=1;incomplete.auditGaps=2;
        incomplete.gaps.put("body-timeout",1);
        incomplete.gaps.put("UNTRUSTED-GAP-LABEL",1);
        String partial=ReceiptLine.render(incomplete);
        ok(partial.contains("saves 0/0 partial")&&!partial.contains("final")&&partial.contains("1 ledger/2 audit"));
        ok(partial.contains("body-timeout=1")&&!partial.contains("UNTRUSTED"));
        ok(partial.contains("companion log coverage incomplete"));n++;

        a.channels.put("PRIVATE-DO-NOT-ECHO",new long[]{2,1});
        a.channels.put("appFiles",new long[]{4,1});
        String bounded=ReceiptLine.render(a);
        ok(!bounded.contains("PRIVATE")&&bounded.contains("appFiles=1/4"));n++;

        b.channels.put("originIn",new long[]{0,0});
        ok(!ReceiptLine.render(b).contains("originIn=0/0"));n++;
        ok("A not run".equals(ReceiptLine.render(new ReceiptLine.Facts(true,0,ReceiptLine.Verdict.NOT_RUN))));n++;
        System.out.println("P6 redacted receipt line: "+n+"/"+n+" checks passed");
    }
}
