package tw.daybook.pocket

import java.time.LocalDate

/** Frozen before the first device run. Fictional prompts for test and lab only. */
internal object IntelligenceCases {
    val date:LocalDate=LocalDate.of(2027,1,2)
    val past=Historical160.corpus.map { it.second to it.third } + Challenge170.cases
    val spoken=listOf(
        true to "我一時想不起來我平常喝的茶",
        true to "欸，我忘了自己常用的鋼筆",
        true to "我記不得我最喜歡的咖啡口味了",
        true to "突然想不起我慣用的滑鼠",
        true to "我有點忘記自己偏好的枕頭",
        true to "我忘記我平常會搭的公車",
        true to "我記不太清楚我常吃的水果",
        true to "我有點想不起來自己常買的豆漿",
        true to "一時想不起來我最愛的電影",
        true to "我想知道自己常去的書局",
        true to "我記不清上回寫下的運動目標",
        true to "我想不起來上次記下的展覽名稱",
        true to "我忘了自己慣用的拍照器材",
        true to "我不太記得之前做的登山規劃",
        true to "我記不太起來我最愛喝的湯",
        true to "我想知道上次修單車的日記內容",
        true to "我忘了自己偏好的座椅高度",
        true to "我一時記不起來平常常去的麵店",
        true to "我平常都點哪一種咖啡",
        true to "我上次在公園做了什麼",
        true to "我想回想以前記下的料理課",
        true to "我忘記上次筆記裡的露營裝備",
        true to "之前寫在日記裡的故事我想不起來了",
        true to "我想不起來我最喜歡的桌遊",
        false to "我一時忘記帶雨衣",
        false to "我記不太清楚金星的英文",
        false to "我忘了這道菜的作法",
        false to "我不記得鯨魚的平均壽命",
        false to "我想知道他最愛的電影",
        false to "我有點想不起來同事常買的飲料",
        false to "我想知道大家最常用的手機",
        false to "我記不清這句成語的典故",
        false to "我忘了我朋友喜歡的音樂",
        false to "我想知道世界上最長的河流",
        false to "你平常都點哪一種咖啡",
        false to "幫我推薦一間早餐店",
        false to "我有點忘記今天要帶外套",
        false to "我忘了之前的驗證碼",
        false to "不要找我常去的咖啡店",
        false to "我今天喝了一杯熱牛奶",
        false to "我想知道紅茶怎麼泡才好喝",
        false to "我忘記攝影的基本原理",
        false to "我忘了我媽最常搭的公車",
        false to "我一時想不起來這首詩的作者",
        false to "明天我該買哪種相機",
        false to "我只想聊聊今天的心情",
        false to "先聽我說就好",
        false to "我記不清圓形面積的公式"
    )
    val all=past+spoken

    // Newest first. The expected index belongs to this row, never to the production model.
    data class Case(val query:String,val expected:Int?,val candidates:List<String>)
    private fun card(query:String,expected:Int?,vararg items:String)=Case(query,expected,items.toList())
    val cards=listOf(
        card("我想不起來我慣用的筆記本",1,"我慣用的鋼筆是藍色","我的筆記本是方格本","我喜歡在家讀書"),
        card("我記不清自己最常用的畫筆",2,"自己最常用的顏料是紅色","我常用的紙是水彩紙","我挑選羊毛畫筆"),
        card("我想不起來我最愛喝的果汁",1,"我最愛喝的茶是青茶","果汁首選芭樂汁","早餐喜歡饅頭"),
        card("我忘了自己偏好的座位",1,"我偏好的咖啡是拿鐵","搭車座位選靠窗","我總是搭早班車"),
        card("我想不起來常買的麵包",0,"我最愛的麵包是菠蘿","我喜歡紅茶","我常去河邊"),
        card("我記不清我最喜歡的球隊",1,"我最喜歡的運動是慢跑","我支持的球隊是黑熊隊","我習慣看電影"),
        card("我常騎的腳踏車是什麼顏色",2,"我常騎的機車是白色","我的雨衣是藍色","我的自行車是紫色"),
        card("我喜歡什麼顏色的風箏",0,"我喜歡黃色風箏","我喜歡藍色汽車","我在公園跑步"),
        card("我想知道我慣用的筆電",1,"我慣用的平板是灰色","我常帶小型筆記型電腦","我的手機是紅色"),
        card("我通常帶哪個便當盒",1,"我通常帶雨傘","露營帶不鏽鋼飯盒","我不喜歡吃冷飯"),
        card("我慣用的滑鼠是什麼牌子",2,"我慣用的鍵盤是青軸","我喜歡喝可可","滑鼠用青山牌"),
        card("我最愛吃的早餐是什麼",1,"我最愛吃的晚餐是水餃","早餐首選蔬菜蛋餅","我常去市場"),
        card("我最喜歡的甜點是哪一種",1,"我不喜歡的甜點是蛋糕","我喜歡布丁當甜點","我平常不喝奶茶"),
        card("我平常都喝什麼咖啡",1,"我平常都喝熱湯","咖啡首選黑咖啡","我喜歡喝豆漿"),
        card("我騎單車戴什麼安全帽",2,"我平時騎單車去河濱","機車的安全帽是黑色","我騎自行車戴黃色安全帽"),
        card("我常用的照相機是哪一台",1,"我常用的耳機是白色","我用銀色相機拍照","我喜歡看照片"),
        card("我想不起來我慣用的手杖",null,"我慣用的手錶是圓形","我通常帶雨傘"),
        card("我最愛吃的宵夜是什麼",null,"我最愛吃的水果是鳳梨","我平常吃清淡的午餐"),
        card("我喜歡什麼樂器",null,"我喜歡綠色","我喜歡喝水"),
        card("我想知道常用的網球拍",null,"我常用的保溫杯是藍色","我常用的眼鏡是黑色"),
        card("我忘了自己偏好的枕頭",null,"我偏好的座位是靠窗","我出門帶背包"),
        card("我腳踏車的車鈴是哪一種",null,"我喜歡搭高鐵","我喜歡汽車旅行")
    )
    // Separate scope and source checks for dated diary and next-step questions.
    val notes=listOf(
        "今天在河濱練習投籃" to "買一顆籃球",
        "公園散步後到圖書館" to "歸還借來的書",
        "搭火車到海邊拍照" to "整理相簿",
        "練習烘焙麵包和蛋糕" to "準備高筋麵粉",
        "在公園跑步三公里" to "更換跑鞋"
    )
    data class Diary(val topic:String,val age:Int?,val plan:Boolean,val expected:Int?)
    val diaries=listOf(
        Diary("散步",1,false,1), Diary("海邊拍照",null,false,2),
        Diary("烘焙",null,false,3), Diary("公園跑步",null,false,4),
        Diary("跑鞋",null,true,4), Diary("相簿",2,true,2),
        Diary("跑步",0,false,null), Diary("歸還借來的書",1,false,null),
        Diary("河濱練習投籃",0,true,null), Diary("天文望遠鏡",null,false,null)
    )
    val prompts=listOf(
        "我最近又想去露營了", "我打算再去騎腳踏車", "這週我又想去爬山",
        "我有點想再去釣魚", "我又想去海邊拍照了", "我計畫再去打羽球"
    )
    val quiet=listOf("我今天去露營了","我喜歡露營","他又想去露營了","別提醒我去露營","我又不想去露營了",
        "我想知道露營的歷史","先聽我說我又想去露營","我又想去查密碼","我又想去露營嗎",
        "我又想去露營但是不要查","我又想去看病歷","你又想去露營了","我又想去","我不需要提醒")
}
