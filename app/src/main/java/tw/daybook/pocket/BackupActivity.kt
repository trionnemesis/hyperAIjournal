package tw.daybook.pocket

import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*

internal class BackupActivity:PrivatePage(){
    private val create=registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){it?.let{uri->unlock(uri,false)}}
    private val select=registerForActivityResult(ActivityResultContracts.OpenDocument()){it?.let{uri->unlock(uri,true)}}
    override fun leave()=finish()
    override fun start()=menu("")
    private fun menu(status:String){
        val page=layout("加密備份")
        page.add(label("只備份這個資料夾的記憶卡與排除紀錄。日記、模型和 API 金鑰不在其中。",16,dark),top=16)
        if(status.isNotBlank())page.add(label(status,16,clay,true),top=12)
        page.add(button("建立加密備份"){create.launch("Daybook-${java.time.LocalDate.now()}.dbk")},top=18)
        page.add(secondary("從備份還原"){select.launch(arrayOf("*/*"))},top=10)
        page.add(label("請保管好密碼，遺失無法復原。舊檔可能含有後來遺忘的內容。只允許還原至沒有卡片和排除紀錄的資料夾。檔案提供者可能同步密文。",14,muted),top=16)
    }
    private fun load(uri:Uri):ByteArray{
        return requireNotNull(contentResolver.openInputStream(uri)).use{input->
            val bytes=ByteArray(Portable.MAX+1)
            var used=0
            while(used<bytes.size){
                val n=input.read(bytes,used,bytes.size-used)
                if(n<0)break
                require(n>0)
                used+=n
            }
            require(used<=Portable.MAX)
            bytes.copyOf(used)
        }
    }
    private fun unlock(uri:Uri,restore:Boolean){
        if(uri.scheme!="content")return menu("請選擇有效檔案。")
        val folder=vault.tree ?: return finish()
        val store=CardStore(applicationContext,folder.toString())
        val page=layout(if(restore)"還原記憶" else "設定備份密碼")
        fun secret(title:String)=field("",title,1){}.apply{
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine=true
            filters=arrayOf(InputFilter.LengthFilter(128))
        }
        val password=secret("至少 12 字，建議使用長密碼")
        val repeat=secret("再次輸入密碼")
        page.add(card().apply{add(password);if(!restore)add(repeat)},top=20)
        val status=label("請勿使用 API 金鑰當密碼。",14,muted)
        page.add(status,top=12)
        page.add(button(if(restore)"解密並檢查" else "加密並儲存"){
            if(working || saving)return@button
            if(password.length()<12 || password.text.isBlank() || !restore && !android.text.TextUtils.equals(password.text,repeat.text)){
                toast("請檢查密碼長度或兩次輸入。");return@button
            }
            val pw=CharArray(password.length()){password.text[it]}
            password.text.clear();repeat.text.clear()
            dismissKeyboard()
            status.text="處理中，請稍候…"
            saving=true
            work=scope.launch{
                try{
                    val state=withContext(Dispatchers.IO){
                        check(vault.tree==folder)
                        if(restore) Portable.open(load(uri),pw)
                        else{
                            val blob=Portable.seal(store.read(),pw)
                            requireNotNull(contentResolver.openOutputStream(uri,"wt")).use{it.write(blob)}
                            check(load(uri).contentEquals(blob))
                            null
                        }
                    }
                    if(state==null)menu("備份已加密並回讀確認。")
                    else{
                        status.text="已解密，取消後不會寫入。"
                        confirm("還原到目前的筆記庫？","共 ${state.rows.size} 筆記憶、${state.hidden.size} 筆排除紀錄，可能包含過去已遺忘的內容。請確認選對備份與目的地。","確認還原"){
                            if(saving || working)return@confirm
                            saving=true
                            scope.launch{
                                try{
                                    withContext(Dispatchers.IO){check(vault.tree==folder);store.update{it.restore(state)}}
                                    menu("還原完成，請重新開啟長期記憶。")
                                }catch(_:Exception){menu("無法還原。請確認目的庫為空且授權有效。")}
                                finally{saving=false}
                            }
                        }
                    }
                }catch(_:Exception){menu("無法完成。請確認檔案、密碼與存取權限。")}
                finally{pw.fill('\u0000');saving=false}
            }
        },top=16)
    }
}
