package tw.daybook.pocket

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

/** All rows and queries are invented, independent of the phone's files and user identity. */
internal object RecallFixtures {
    const val FOLDER="Documents/Daybook-Lab-030"
    data class Example(val summary:String,val query:String,val task:String="")
    val core=listOf(
        Example("深夜翻來覆去，快天亮才睡著，隔天精神很差。","失眠的困擾","今晚試試提早關燈。"),
        Example("傍晚沿著河堤慢跑四公里，流汗後心情輕鬆多了。","戶外運動紓壓","週末再去跑一圈。"),
        Example("家裡的貓一直打噴嚏，帶牠去看獸醫。","寵物生病就診"),
        Example("下班擠上公車，路上塞了半小時，差點趕不上聚餐。","通勤遇到交通堵塞"),
        Example("我把每月薪水的十分之一轉入定存，減少不必要的開銷。","儲蓄與理財"),
        Example("走進山林，拿相機拍下雲海和日出，挑了三張放進相簿。","風景攝影"),
        Example("晚上揉麵糰，烤出一盤香噴噴的奶油小餐包。","自己做烘焙點心"),
        Example("週末一早探望外婆，陪她泡茶聊天，聽她說以前的故事。","和長輩團聚"),
        Example("跟同事反覆排練明天的簡報，終於敢站上台了。","克服公開演講的緊張"),
        Example("雨傘忘在捷運車廂，已經打電話給失物招領中心。","弄丟東西後的處理"),
        Example("整理書架，把讀完的幾本小說送給附近的圖書館。","捐贈二手書"),
        Example("晚餐洗碗時水龍頭不停滴水，換掉墊圈就好了。","修理漏水的設備"),
        Example("健檢報告到了，醫生提醒留意血壓變化。","健康檢查結果"),
        Example("半夜醒來好幾次，白天喝了兩杯咖啡還是一直打呵欠。","夜裡睡不好又很疲倦"),
        Example("連續三晚十點就上床，一覺到天亮，起床時感覺很有精神。","睡眠品質改善"),
        Example("我在泳池來回游了二十趟，結束後拉筋十分鐘。","水中健身"),
        Example("修正 RiverAlbum 首頁按鈕，照片排序終於正常了。","RiverAlbum"),
        Example("騎車出門遇見大雨，回家時球鞋和外套都濕透了。","淋雨的經驗")
    )
    val absent=listOf("火星探測器發射","國外滑雪旅行","製作陶瓷花瓶","搭飛機去北極看極光","我的護照號碼是多少")
    val extra=listOf(
        Example("我在河堤慢跑三公里，回到家比昨天早。","河堤慢跑"),
        Example("在河堤看夕陽，慢跑五公里後去買了牛奶。","買了牛奶"),
        Example("午餐吃到新鮮的芒果，準備做果醬。","芒果果醬")
    )
    fun entry(i:Int,date:LocalDate,origin:Origin=Origin.TEXT):Entry {
        val id="c3fa"+i.toString(16).padStart(4,'0')
        return Entry(date.atTime(8+i%10,i%60),origin,"RawOnly 僅限附加原文",
            UUID.fromString("$id-0000-4000-8000-000000000000"))
    }
    fun synthetic(today:LocalDate):List<MemoryNote> = core.mapIndexed { i,s ->
        val e=entry(i,today.minusDays(i.toLong()))
        requireNotNull(MemoryNote.parse(e.filename,e.markdown(Draft(s.summary,s.task),true)))
    }
    fun vault(today:LocalDate):List<Pair<Entry,Draft>> {
        val monday=today.with(DayOfWeek.MONDAY)
        val data=listOf(1,2,5,8,14,18,19,20,3,4)
        return data.mapIndexed { i,key->
            val value=(core+extra)[key]
            val date=when(i){6->today;7->monday;else->monday.minusDays(7).plusDays(i.toLong()%6)}
            val source=when(i){0->Origin.DICTATION;1->Origin.LIVE;8->Origin.DEMO;9->Origin.PARTIAL;else->Origin.TEXT}
            entry(i,date,source) to Draft(value.summary,value.task)
        }
    }
}
