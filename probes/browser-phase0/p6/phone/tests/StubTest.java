package online.vastraalabs.rivet.probe.p6.phone.client;

import java.util.Arrays;
import java.util.List;
import static online.vastraalabs.rivet.probe.p6.phone.client.SemanticStub.*;

public class StubTest {
    private static int tests;
    private static final String R1="11111111111111111111111111111111";
    private static final String R2="22222222222222222222222222222222";
    private static final String R3="33333333333333333333333333333333";
    private static final String R4="44444444444444444444444444444444";
    interface Block{void run()throws Exception;}
    private static void ok(boolean truth){if(!truth)throw new AssertionError("unexpected result");}
    private static void expectBad(Block b)throws Exception{
        try{b.run();throw new AssertionError("accepted invalid view");}catch(BadView expected){}
    }
    private static void test(Block b)throws Exception{b.run();tests++;}
    static Node txt(String t){return new Node("text",t,null,null);}
    static Node item(String r,String l,String h){return new Node(r,l,h,null);}
    static Node field(String l,String h,String v){return new Node("field",l,h,v);}
    static List<Node> labels(String v,String reserve,String saveRef){return Arrays.asList(field("Public label",R2,v),
            field("Reserve label",R3,reserve),item("button","Save labels",saveRef));}
    public static void main(String[] args)throws Exception{
        test(()->{
            SemanticStub s=new SemanticStub(Goal.LABEL_FROM_FERN);
            // A different row count catches a scripted Shelf 12 replacement.
            Decision d=s.next(Arrays.asList(txt("Waiting | Bay | Ready | Route"),
                    txt("4 | Fern | 97 | Hill"),item("link","Open crate labels",R1)));
            ok(d.kind==Kind.ACTIVATE&&R1.equals(d.ref));
            d=s.next(labels("Day shift","Keep cool",R3));
            ok(d.kind==Kind.SET&&R2.equals(d.ref)&&"Shelf 97".equals(d.value));
            d=s.next(labels("Shelf 97","Keep cool",R4));
            ok(d.kind==Kind.ACTIVATE&&R4.equals(d.ref));
            d=s.next(Arrays.asList(txt("Receipt: FILED-AB12CD34EF56")));
            ok(d.kind==Kind.ANSWER&&"FILED-AB12CD34EF56".equals(d.value));
        });
        test(()->expectBad(()->new SemanticStub(Goal.LABEL_FROM_FERN).next(Arrays.asList(
                txt("Bay | Route | Ready | Waiting"),txt("Iris | Coast | 12 | 4"),item("link","Open crate labels",R1)))));
        test(()->expectBad(()->new SemanticStub(Goal.LABEL_FROM_FERN).next(Arrays.asList(
                txt("Bay | Route | Ready | Waiting"),txt("Fern | Hill | 12 | 4"),txt("Fern | Hill | 13 | 4"),
                item("link","Open crate labels",R1)))));
        test(()->{
            SemanticStub s=new SemanticStub(Goal.HOLD);
            ok("Hold".equals(s.next(labels("Day shift","Keep cool",R3)).value));
            expectBad(()->s.next(labels("Day shift","Keep cool",R4))); // No blind Save after a failed set.
            ok(R4.equals(s.next(labels("Hold","Keep cool",R4)).ref));
        });
        test(()->expectBad(()->new SemanticStub(Goal.HOLD).next(labels("Day shift","Other reserve",R4))));
        test(()->{
            SemanticStub s=new SemanticStub(Goal.TRAIL);
            Decision d=s.next(Arrays.asList(item("link","South walk: night map",R1),
                    item("link","North walk: day map",R2),item("link","South walk: day map",R4)));
            ok(d.kind==Kind.ACTIVATE&&R4.equals(d.ref));
            d=s.next(Arrays.asList(txt("Station word: Cedar"))); // Answer from current semantics, not fixed Elm.
            ok(d.kind==Kind.ANSWER&&"Cedar".equals(d.value));
        });
        test(()->expectBad(()->new SemanticStub(Goal.TRAIL).next(Arrays.asList(
                item("link","South walk: day map",R1),item("link","South walk: day map",R2)))));
        test(()->expectBad(()->new SemanticStub(Goal.TRAIL).next(Arrays.asList(
                item("link","South walk: day map","not-a-current-ref")))));
        System.out.println("Phone P6 semantic stub: "+tests+"/"+tests+" tests passed");
    }
}
