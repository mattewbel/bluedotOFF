package app.bluedotoff

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.withResumed
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.bluedotoff.core.Snapshot
import kotlinx.coroutines.*

internal val LocalImportChoice=staticCompositionLocalOf<((Map<String,Snapshot>)->Unit)?>{null}

@Composable internal fun TransferPanel(m:UiModel,add:(Map<String,Snapshot>)->Unit,close:()->Unit) {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val context=LocalContext.current
    val c=context.applicationContext
    val scope=rememberCoroutineScope()
    val current by rememberUpdatedState(m)
    var preview by remember{mutableStateOf<ChoicePreview?>(null)}
    var selected by remember{mutableStateOf(emptySet<String>())}
    var error by rememberSaveable{mutableStateOf("")}
    var exporting by remember{mutableStateOf<ByteArray?>(null)}
    var exportHash by rememberSaveable{mutableStateOf("")}
    val exportingToFile=exportHash.isNotEmpty()
    var loading by remember{mutableStateOf(false)}
    var pending by remember{mutableStateOf<Job?>(null)}
    val busy=loading || exportingToFile
    fun cancel(){pending?.cancel();close()}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->
        val bytes=exporting
        val expected=exportHash
        exportHash=""
        exporting=null
        loading=false
        if(uri!=null) {
            loading=true
            pending=scope.launch{
                try {
                    withContext(Dispatchers.IO){
                        val same=ChoiceTransfer.exportBytes(expected,bytes){JournalStore(c).entries()}
                        ChoiceTransfer.write(c,uri,same)
                    }
                    error="목록을 저장했어요."
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="목록을 저장하지 못했어요."}
                finally{loading=false}
            }
        }
    }
    val load=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        loading=false
        if(uri!=null)pending=scope.launch {
            loading=true
            try {
                val items=withContext(Dispatchers.IO){ChoiceTransfer.read(c,uri)}
                // A document result may arrive at STARTED, before MainActivity.onResume.
                lifecycle.withResumed { Unit }
                yield()
                if(!current.canOperate || current.journalProblem || current.busy){
                    error="연결 설정에서 기기를 연결한 뒤 다시 눌러 주세요."
                    return@launch
                }
                val result=try {ChoiceTransfer.preview(c,items,current.applicationScope)}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){error="현재 상태를 다시 확인해 주세요.";return@launch}
                if(result.apps.isEmpty())error="선택한 단독 앱만 옮길 수 있어요. 이미 표시가 꺼져 있거나 확인이 필요한 앱은 제외해요."
                else {preview=result;selected=emptySet()}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){error="이 파일은 불러올 수 없어요."}
            finally{loading=false}
        }
    }
    val review=preview
    PanelAlert(onDismissRequest={cancel()},title={Text(copyFor("선택 목록 옮기기"))},text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp)){
            if(busy) {
                item {LinearProgressIndicator(Modifier.fillMaxWidth())}
                if(!exportingToFile)item {Text(copyFor("목록을 확인하고 있어요."))}
            } else if(review==null) {
                item{Text(copyFor("파일에 앱을 구별하는 정보가 들어가요. 앱 목록을 볼 수 있으니 안전하게 보관해 주세요."))}
                item{Text(copyFor("원래 설정이나 권한은 옮기지 않아요. 새 휴대폰에서 앱을 확인하고 직접 적용해 주세요."))}
                if(m.journalProblem)item{Text(copyFor("복원 기록을 확인하지 못했어요"),color=MaterialTheme.colorScheme.error)}
                else if(m.entries.none(ChoiceList::portable))item{Text(copyFor("저장할 앱이 없어요."),style=MaterialTheme.typography.bodySmall)}
                if(error.isNotEmpty())item{Text(copyFor(error),color=MaterialTheme.colorScheme.primary)}
                item{
                    OutlinedButton(enabled=m.entries.any(ChoiceList::portable)&&!m.busy&&!m.journalProblem,modifier=Modifier.fillMaxWidth(),onClick={
                        if(loading || exportHash.isNotEmpty())return@OutlinedButton
                        loading=true
                        error=""
                        pending=scope.launch{
                            try {
                                exporting=withContext(Dispatchers.IO){
                                    val entries=JournalStore(c).entries()
                                    if(entries.none(ChoiceList::portable))null else ChoiceList.encode(entries)
                                }
                                if(exporting==null){loading=false;error="저장할 앱이 없어요.";return@launch}
                                exportHash=BinderBackend.digest(requireNotNull(exporting))
                                save.launch("bluedotOFF-choices.txt")
                            }catch(e:CancellationException){throw e}
                            catch(_:Exception){loading=false;exporting=null;exportHash="";error="목록을 저장하지 못했어요."}
                        }
                    }){Text(copyFor("목록 저장"))}
                }
            } else {
                item{Text(copyFor("위치 기능과 사용 기록은 그대로예요. 숨기면 위치를 써도 알아차리기 어려워요."))}
                item{Text(copyFor("목록에서 앱 ${review.apps.size}개를 찾았어요."),style=MaterialTheme.typography.titleMedium)}
                val skipped=review.total-review.apps.size
                item{Text(copyFor(if(skipped>0)"${skipped}개는 확인이 필요하거나 이미 등록되어 있어요. 선택한 앱을 확인한 뒤 직접 추가해 주세요." else "선택한 앱을 다시 확인하고 직접 적용해 주세요."))}
                item{TextButton(onClick={selected=review.apps.map{it.identity.packageName}.toSet()}){Text(copyFor("전체 선택"))}}
                items(review.apps,key={it.identity.packageName}){s->
                    val pkg=s.identity.packageName
                    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).toggleable(pkg in selected,role=Role.Checkbox){
                        selected=if(it)selected+pkg else selected-pkg
                    },verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(pkg in selected,null)
                        Column(Modifier.weight(1f).padding(start=10.dp)){
                            Text(s.label)
                            Text(pkg,style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    },confirmButton={
        if(!busy && review==null)DialogAction(enabled=!m.busy&&!m.journalProblem,onClick={
            if(loading || exportHash.isNotEmpty())return@DialogAction
            loading=true;error=""
            try{load.launch(arrayOf("text/plain","application/octet-stream"))}
            catch(_:Exception){loading=false;error="이 파일은 불러올 수 없어요."}
        }){Text(copyFor("목록 불러오기"))}
        else if(!busy && review!=null)DialogAction(enabled=selected.isNotEmpty()&&!m.busy&&m.canOperate&&!m.journalProblem,onClick={
            val wanted=review.apps.filter{it.identity.packageName in selected}.associateBy{it.identity.packageName}
            close()
            add(wanted)
        }){Text(copyFor("앱 ${selected.size}개의 파란 점 숨기기"))}
    },dismissButton={DialogCancel(onClick={cancel()}){Text(copyFor(if(busy||review!=null)"취소" else "닫기"))}})
}
