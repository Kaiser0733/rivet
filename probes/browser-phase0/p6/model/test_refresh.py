"""Controlled facts about one previous refresh only; no target selection or action injection."""
import copy,json,unittest
import model_host as h

def req(ref="newRef",task="continue my task",value="visible",history=None):
    return {"task":task,"history":[] if history is None else history,"snapshot":{"nodes":[
        {"role":"text","label":"Title"},
        {"role":"field","label":"First","value":value,"ref":ref},
        {"role":"button","label":"Decoy","ref":ref+"b"}]}}
def payload(raw):
    return json.loads(raw.split(b'<|im_start|>user\n',1)[1].split(b'<|im_end|>',1)[0])
class Refresh(unittest.TestCase):
    def test_first_has_no_new_message(self):
        a=h.RefreshReceipt();x=req()
        self.assertEqual(0,a.count(x));self.assertNotIn('refresh_receipt',payload(h.make_prompt(x,a.count(x))))
    def test_new_handles_same_visible_and_causal_previous_read(self):
        a=h.RefreshReceipt();old=req("OldSensitiveHandle");now=req("newRef")
        a.after(old,"snapshot",0,True)
        self.assertEqual(1,a.count(now));p=h.make_prompt(now,a.count(now))
        self.assertNotIn(b'OldSensitiveHandle',p)
        body=payload(p);self.assertEqual(body["current_snapshot"],now["snapshot"])
        self.assertEqual(body["refresh_receipt"]["consecutive_unchanged_refreshes"],1)
        self.assertNotIn("target",body["refresh_receipt"]);self.assertNotIn("ref",body["refresh_receipt"])
        a.after(now,"snapshot",1,True);self.assertEqual(2,a.count(req("third")))
    def test_changed_value_role_order_task_and_history_get_no_note(self):
        a=h.RefreshReceipt();x=req();a.after(x,"snapshot",0,True)
        variants=[req(task="replacement"),req(value="changed"),req(history=[{"decision":{"action":"activate","target":"shown"}}])]
        order=copy.deepcopy(x);order["snapshot"]["nodes"].reverse();variants.append(order)
        role=copy.deepcopy(x);role["snapshot"]["nodes"][0]["role"]="heading";variants.append(role)
        for y in variants:
            self.assertEqual(0,a.count(y));self.assertNotIn("refresh_receipt",payload(h.make_prompt(y,a.count(y))))
    def test_intervening_non_read_failed_delivery_or_uncertain_shape(self):
        for action,delivered in (("activate",True),("set",True),("answer",True),("snapshot",False)):
            a=h.RefreshReceipt();a.after(req(),"snapshot",0,True);a.after(req(),action,1,delivered)
            self.assertEqual(0,a.count(req()))
        x=req(history=[{"ref":"old_handle"}]);self.assertIsNone(h.RefreshReceipt.visible_key(x))
        x=req();x["snapshot"]["nodes"][0]["url"]="not-inspected";self.assertIsNone(h.RefreshReceipt.visible_key(x))
    def test_old_refs_are_never_retained_by_feedback_tracker(self):
        a=h.RefreshReceipt();a.after(req("shouldNeverPersist"),"snapshot",0,True)
        self.assertNotIn("shouldNeverPersist",repr(a.pending))
        a.clear();self.assertIsNone(a.pending)
    def test_same_grammar_all_decoys_present_no_extra_model_calls(self):
        a=h.RefreshReceipt();x=req();a.after(x,"snapshot",0,True)
        first=payload(h.make_prompt(x));later=payload(h.make_prompt(x,a.count(x)))
        later.pop("refresh_receipt");self.assertEqual(first,later)
        self.assertIn(b"newRefb",h.grammar(x["snapshot"]));self.assertIn(b"newRef",h.grammar(x["snapshot"]))
if __name__=="__main__":unittest.main()
