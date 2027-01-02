package tw.daybook.pocket

/** Draft and recognizer text are distinct. Neither is submitted without a user action. */
internal data class VoiceReading(val original:String,val draft:String=original,val recovered:Boolean=false,
                                 val options:List<String> = emptyList(),val rescue:Boolean=false) {
    val changed get()=original!=draft
}

internal class MandarinReview(private val lex:MeloLexicon,private val simplify:(String)->String) {
    private data class Cue(val word:String,val context:Regex)
    companion object {
        private val names=Regex("叫做|叫作|名字|叫我|朋友叫|他叫|她叫|叫他|叫她|人名|姓氏|姓名|名叫|暱稱|帳號|電話|密碼|身分證|地址|代號|網址|[a-zA-Z@#]")
        private val people=Regex("先生|小姐|女士|醫師|老師|同學|經理|主任|醫生|阿姨|爺爺|奶奶")
        internal const val fixed="不沒無否未非別勿禁止只再改撤零〇一二兩三四五六七八九十百千萬年月日週周天星期禮拜昨今後前早晚時點分秒去有在嗎誰他她它的和跟了"
        private val week=Regex("""([上本下這每])周(?!先生|小姐|女士|老師|醫師|主任|同學|董|家|姓)|周末""")
        private val animal=Regex("""([一二兩三四五六七八九十百幾\d])只(?=白鷺鷥|貓|狗|鳥|兔|魚鷹|蝴蝶|麻雀|小狗|小貓|小鳥|老鷹|松鼠|鴨)""")
        private const val radius=9
        private val boundary="。，；！？,.!?;、\n"
        private val rules=listOf(
            Cue("白鷺鷥",Regex("隻|只|水鳥|飛過|稻田|濕地")),
            Cue("慢跑",Regex("公里|運動|晨跑|河堤|跑步|操場|健身|有去[慢漫曼蔓]跑|去[慢漫曼蔓]跑嗎")),
            Cue("河堤",Regex("沿著|散步|慢跑|跑步|騎車|公里|自行車")),
            Cue("公園",Regex("散步|慢跑|野餐|遛狗|溜滑梯")),
            Cue("散步",Regex("公園|河邊|飯後|沿著|海邊")),
            Cue("運動",Regex("健身|跑步|球場|熱身|打球")),
            Cue("騎車",Regex("自行車|腳踏車|單車|騎到")),
            Cue("腳踏車",Regex("騎|單車|自行車")),
            Cue("流汗",Regex("運動|跑步|慢跑|熱身|打球|健身")),
            Cue("圖書館",Regex("借書|還書|看書|借閱")),
            Cue("早餐",Regex("吃|三明治|蛋餅|早餐店")),
            Cue("咖啡",Regex("杯|喝|拿鐵|沖泡")),
            Cue("會議",Regex("開會|簡報|會議室|議程")),
            Cue("筆記",Regex("整理|抄寫|摘錄|讀書")),
            Cue("搭車",Regex("車站|公車|火車|捷運"))
        )
    }
    /** A per-call syllable cache contains no text after returning. */
    private fun sounds(): (Char)->Int {
        val cache=HashMap<Char,Int>()
        return {c->cache.getOrPut(c){
            if(c !in '\u3400'..'\u9fff')0 else simplify(c.toString()).singleOrNull()?.let{lex.syllable(it)} ?: 0
        }}
    }
    fun check(raw:String,other:List<String> = emptyList()):VoiceReading {
        if(raw.isEmpty() || raw.length>160 || names.containsMatchIn(raw) || people.containsMatchIn(raw))return VoiceReading(raw)
        var text=week.replace(raw){it.value.replace('周','週')}
        val code=sounds()
        for((word,context) in rules){
            if(!context.containsMatchIn(text))continue
            for(i in 0..(text.length-word.length)){
                val candidate=text.substring(i,i+word.length)
                if(candidate==word || candidate.indices.none {candidate[it]==word[it]})continue
                val changes=candidate.indices.filter {candidate[it]!=word[it]}
                if(changes.any {k->candidate[k] in fixed || word[k] in fixed ||
                    code(word[k])==0 || code(candidate[k])!=code(word[k])})continue
                // Find evidence in the same clause, close to this occurrence only. A correct
                // earlier occurrence neither licenses nor suppresses a later correction.
                var left=i
                var right=i+word.length
                while(left>0 && i-left<radius && text[left-1] !in boundary)left--
                while(right<text.length && right-i-word.length<radius && text[right] !in boundary)right++
                if(!context.containsMatchIn(text.substring(left,right)))continue
                if(word=="公園" && text.getOrNull(i+2)?.let {it.isDigit() || it in "前年一二三四五六七八九十"}==true)continue
                text=text.replaceRange(i,i+word.length,word)
            }
        }
        text=animal.replace(text){it.groupValues[1]+"隻"}
        val options=if(text!=raw)emptyList() else other.asSequence().filter {suggestion->
            if(suggestion.length!=raw.length || names.containsMatchIn(suggestion) ||
                people.containsMatchIn(suggestion))return@filter false
            val k=raw.indices.singleOrNull {raw[it]!=suggestion[it]} ?: return@filter false
            val a=raw[k]
            val b=suggestion[k]
            a !in fixed && b !in fixed && a!='明' && b!='明' &&
                code(a)>0 && code(a)==code(b)
        }.distinct().take(2).toList()
        return VoiceReading(raw,text,options=options)
    }

    /** Invoked only on explicit request. One replacement per candidate, no fuzzy dates,
     * private training, outside folders or plan/raw text. No suggestion on a tie. */
    fun suggest(raw:String,query:RecallQuery,notes:List<MemoryNote>,active:()->Unit={}):String? {
        if(query.error!=null || query.planOnly || raw.length !in 2..160 ||
            names.containsMatchIn(raw) || people.containsMatchIn(raw))return null
        val code=sounds()
        val variations=mutableMapOf<String,Int>()
        val attested=mutableSetOf<String>()
        val eligible=notes.asSequence().filter {it.day<=query.through && (query.from==null || it.day>=query.from) &&
            it.file !in query.exclude && (query.restrict.isEmpty() || it.file in query.restrict)}
        val letters=raw.withIndex().filter{it.value !in fixed && code(it.value)>0}
            .groupBy({code(it.value)},{it.index})
        var budget=180000
        var pairs=0
        for(note in eligible){
            active()
            val s=note.summary
            budget-=s.length
            if(budget<0)return null
            for(i in s.indices){
                val c=s[i]
                if(c in fixed || c !in '\u3400'..'\u9fff')continue
                val targets=letters[code(c)] ?: continue
                for(j in targets){
                    if((c=='明' || raw[j]=='明') && raw.getOrNull(j+1)?.let {it in "天日早晚年"}==true)continue
                    if(++pairs>80000)return null
                    var l=0
                    var r=0
                    while(l<4 && i>l && j>l && s[i-l-1] in '\u3400'..'\u9fff' && s[i-l-1]==raw[j-l-1])l++
                    while(r<4 && i+r+1<s.length && j+r+1<raw.length && s[i+r+1] in '\u3400'..'\u9fff' && s[i+r+1]==raw[j+r+1])r++
                    // One shared character alone would turn 光名碼頭 into 光明碼頭
                    // on the unrelated evidence of 光明書店.
                    if(l+r<2)continue
                    if(c==raw[j]){
                        for(k in (j-l)..j)for(m in j..(j+r))if(m>k)attested.add(raw.substring(k,m+1))
                        continue
                    }
                    val original=raw.substring(j-l,j+r+1)
                    if(original in attested || original in s)continue
                    val option=raw.replaceRange(j,j+1,c.toString())
                    variations[option]=maxOf(variations[option] ?: 0,l+r+1)
                }
            }
        }
        val valid=variations.filter { (replacement,len)->
            val at=raw.indices.first{raw[it]!=replacement[it]}
            (maxOf(0,at-len+1)..minOf(at,raw.length-len)).none {i->raw.substring(i,i+len) in attested}
        }
        val best=valid.values.maxOrNull() ?: return null
        return valid.entries.singleOrNull {it.value==best}?.key
    }
}
