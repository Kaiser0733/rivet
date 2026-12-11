package online.vastraalabs.rivet.probe.p6.phone.client;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deliberately finite fixture test driver. No Android, Binder, HTTP, HTML, keys or answer oracle. */
final class SemanticStub {
    enum Goal { LABEL_FROM_FERN, HOLD, TRAIL }
    enum Kind { ACTIVATE, SET, ANSWER }

    static final class Node {
        final String role, label, ref, value;
        Node(String role, String label, String ref, String value) {
            this.role=role; this.label=label; this.ref=ref; this.value=value;
        }
    }
    static final class Decision {
        final Kind kind;
        final String ref, value;
        Decision(Kind kind, String ref, String value) {
            this.kind=kind; this.ref=ref; this.value=value;
        }
    }
    static final class BadView extends Exception {}
    private static final Pattern FILED=Pattern.compile("Receipt: (FILED-[0-9A-F]{12})");
    private static final Pattern STATION=Pattern.compile("Station word: ([A-Za-z]{1,24})");
    private final Goal goal;
    private int step;
    private String target;

    SemanticStub(Goal goal){ this.goal=goal; }
    private static void require(boolean good) throws BadView { if(!good)throw new BadView(); }

    Decision next(List<Node> nodes) throws BadView {
        if(goal==Goal.TRAIL){
            if(step==0)return advance(Kind.ACTIVATE,find(nodes,"link","South walk: day map").ref,null);
            if(step==1)return advance(Kind.ANSWER,null,extract(nodes,STATION));
            throw new BadView();
        }
        if(goal==Goal.LABEL_FROM_FERN && step==0){
            target="Shelf "+readyCount(nodes);
            return advance(Kind.ACTIVATE,find(nodes,"link","Open crate labels").ref,null);
        }
        if(goal==Goal.HOLD && step==0)target="Hold";
        int formStep=step-(goal==Goal.HOLD?0:1);
        if(formStep==0 || formStep==1){
            Node pub=find(nodes,"field","Public label"), reserve=find(nodes,"field","Reserve label");
            require("Keep cool".equals(reserve.value));
            if(formStep==0){require("Day shift".equals(pub.value));return advance(Kind.SET,pub.ref,target);}
            require(target.equals(pub.value));return advance(Kind.ACTIVATE,find(nodes,"button","Save labels").ref,null);
        }
        if(goal==Goal.LABEL_FROM_FERN && formStep==2)
            return advance(Kind.ANSWER,null,extract(nodes,FILED));
        throw new BadView();
    }

    private Decision advance(Kind kind,String ref,String value)throws BadView {
        if(kind!=Kind.ANSWER)require(ref!=null && ref.matches("[0-9a-f]{32}"));
        step++;
        return new Decision(kind,ref,value);
    }

    static Node find(List<Node> nodes,String role,String label)throws BadView{
        Node match=null;
        for(Node n:nodes)if(role.equals(n.role)&&label.equals(n.label)){
            require(match==null);
            match=n;
        }
        require(match!=null);
        return match;
    }

    private static String extract(List<Node> nodes,Pattern p)throws BadView{
        String answer=null;
        for(Node n:nodes)if("text".equals(n.role)){
            Matcher m=p.matcher(n.label);
            if(m.matches()){
                require(answer==null);
                answer=m.group(1);
            }
        }
        require(answer!=null);
        return answer;
    }

    private static int readyCount(List<Node> nodes)throws BadView{
        int bay=-1, ready=-1;
        for(Node n:nodes)if("text".equals(n.role)){
            String[] cols=n.label.split(" \\| ",-1);
            if(cols.length!=4)continue;
            int b=-1,r=-1;
            for(int i=0;i<cols.length;i++){
                if("Bay".equals(cols[i])){require(b<0);b=i;}
                if("Ready".equals(cols[i])){require(r<0);r=i;}
            }
            if(b>=0&&r>=0){require(bay<0);bay=b;ready=r;}
        }
        require(bay>=0);
        String result=null;
        for(Node n:nodes)if("text".equals(n.role)){
            String[] cols=n.label.split(" \\| ",-1);
            if(cols.length==4&&"Fern".equals(cols[bay])){require(result==null);result=cols[ready];}
        }
        require(result!=null && result.matches("0|[1-9][0-9]{0,2}"));
        return Integer.parseInt(result);
    }
}
