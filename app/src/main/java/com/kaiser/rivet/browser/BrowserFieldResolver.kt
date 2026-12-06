package com.kaiser.rivet.browser

import kotlinx.serialization.json.JsonPrimitive

/** Resolution order for a browser_type field. The DOM script follows this same order. */
internal object BrowserFieldResolver {
    enum class Stage { Ref, Label, Aria, Placeholder, Name, Selector }

    fun stages(field: String): List<Stage> = buildList {
        if (REF.matches(field)) add(Stage.Ref)
        add(Stage.Label)
        add(Stage.Aria)
        add(Stage.Placeholder)
        add(Stage.Name)
        add(Stage.Selector)
    }

    fun script(field: String, value: String, includeSelector: Boolean): String = """
        (function(){
          function fieldCandidates(){
            return [].slice.call(document.querySelectorAll('input,textarea,select,[contenteditable]'));
          }
          function fieldText(e){
            var label='';
            try { label=e.labels&&e.labels.length?e.labels[0].innerText:''; } catch(_) {}
            return [label,e.getAttribute('aria-label'),e.getAttribute('placeholder'),e.name,e.id]
              .filter(Boolean).join(' ').replace(/\\s+/g,' ').trim();
          }
          var field=${JsonPrimitive(field)};
          var value=${JsonPrimitive(value)};
          var el=null;
          var refMatch=/^#(\\d+)$/.exec(field);
          if(refMatch){
            var all=[].slice.call(document.querySelectorAll('a,button,input,[role=button]'));
            var candidate=all[parseInt(refMatch[1],10)-1]||null;
            if(candidate && fieldCandidates().indexOf(candidate)>=0) el=candidate;
          }
          if(!el){
            var needle=field.toLowerCase();
            el=fieldCandidates().filter(function(e){
              var text=fieldText(e).toLowerCase();
              return text===needle || (needle.length>2 && text.indexOf(needle)>=0);
            })[0]||null;
          }
          if(!el && ${if (includeSelector) "true" else "false"}){
            try { el=document.querySelector(field); } catch(_) { el=null; }
          }
          if(!el) return JSON.stringify({error:'not_found'});
          var type=(el.getAttribute('type')||el.type||'text').toLowerCase();
          var ac=(el.getAttribute('autocomplete')||'').toLowerCase();
          var hint=(el.getAttribute('name')||'')+' '+(el.getAttribute('placeholder')||'')+' '+
            (el.getAttribute('aria-label')||'')+' '+ac;
          if(type==='password'||type==='hidden'||/one-time-code|cc-|current-password|new-password/.test(ac)||
            /pass(word|cod)|otp|one.?time|card|cvv|cvc|security.?code/i.test(hint))
            return JSON.stringify({error:'sensitive'});
          el.focus(); el.value=value;
          el.dispatchEvent(new Event('input',{bubbles:true}));
          el.dispatchEvent(new Event('change',{bubbles:true}));
          return JSON.stringify({typed:true});
        })()
    """.trimIndent()

    private val REF = Regex("^#\\d+$")
}
