package app.bluedotoff

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

@Composable internal fun copyFor(value:String)=UiText.text(LocalContext.current,value)
private fun dateText(c:Context,time:Long)= DateFormat.getDateTimeInstance(
    DateFormat.SHORT,DateFormat.SHORT,c.resources.configuration.locales[0]).format(Date(time))

@Composable private fun AppLine(pkg:String,label:String,open:()->Unit){
    Column(Modifier.fillMaxWidth().heightIn(min=52.dp).clickable(onClick=open).padding(vertical=8.dp)){
        Text(label,style=MaterialTheme.typography.titleMedium)
        if(pkg!=label)Text(pkg,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun PendingWorkLink(m:UiModel,select:(String)->Unit) {
    val c=LocalContext.current
    val scope=rememberCoroutineScope()
    var opened by remember{mutableStateOf(false)}
    var pending by remember{mutableStateOf(UnfinishedWork.Pending())}
    LaunchedEffect(m.entries,m.completion,m.busy,m.journalProblem){
        if(m.busy || m.journalProblem){pending=UnfinishedWork.Pending();opened=false;return@LaunchedEffect}
        pending=withContext(Dispatchers.IO){UnfinishedWork.read(c)}
    }
    if(pending.size==0)return
    TextButton(onClick={opened=true},modifier=Modifier.fillMaxWidth()){
        Text(copyFor("이전 작업 확인")+" · "+pending.size)
    }
    if(!opened)return
    val labels=remember(m.entries,m.discovered){m.entries.associate{it.identity.packageName to it.label}+m.discovered.associate{it.packageName to it.label}}
    PanelAlert(onDismissRequest={opened=false},title={Text(copyFor("이전 작업 확인"))},
        text={
            LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp)){
                item {Text(copyFor("끝난 앱은 뺐어요. 앱이나 설정이 바뀌었다면 직접 확인해 주세요."))}
                listOf("추가할 앱 확인" to pending.add,"복원할 앱 확인" to pending.restore).forEach{(title,group)->
                    if(group.isNotEmpty()){
                        item{Text(copyFor(title),color=MaterialTheme.colorScheme.primary)}
                        items(group.sortedBy{labels[it]?:it},key={it}){pkg->
                            AppLine(pkg,labels[pkg]?:pkg){opened=false;select(pkg)}
                        }
                    }
                }
            }
        },confirmButton={DialogAction(onClick={opened=false}){Text(copyFor("닫기"))}},
        dismissButton={DialogCancel(onClick={
            val shown=pending
            scope.launch{
                if(withContext(Dispatchers.IO){UnfinishedWork.dismiss(c,shown)})pending=UnfinishedWork.Pending()
                opened=false
            }
        }){Text(copyFor("이전 작업 안내만 지우기"))}})
}

private data class Observations(val rows:List<ReapplyHistoryItem>,val recap:NightRecap,val now:Long)

@Composable internal fun HistoryTools(m:UiModel) {
    var mode by remember{mutableStateOf(0)}
    val c=LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box{
        IconButton(onClick={open=true}){Icon(Icons.Filled.MoreVert,contentDescription=copyFor("기록 도구"))}
        DropdownMenu(expanded=open,onDismissRequest={open=false}){
            DropdownMenuItem(text={Text(copyFor("파란 점이 보였어요"))},onClick={open=false;mode=1})
            DropdownMenuItem(text={Text(copyFor("어젯밤 기록"))},onClick={open=false;mode=2})
        }
    }
    if(mode==0)return
    var selected by remember(mode){mutableStateOf<String?>(null)}
    var query by remember(mode){mutableStateOf("")}
    var data by remember(mode){mutableStateOf<Observations?>(null)}
    var error by remember(mode){mutableStateOf(false)}
    LaunchedEffect(mode,m.completion,m.reapplyHistory,m.entries){
        error=false
        data=withContext(Dispatchers.IO){
            runCatching {
                val rows=ReapplyHistoryStore(c).entries()
                val links=WatchEvidence.linkTimes(c)
                val now=System.currentTimeMillis()
                Observations(rows,NightRecap.compute(rows,links,now),now)
            }.getOrNull()
        }
        error=data==null
    }
    val observations=data
    val pkg=selected
    fun close(){if(selected!=null)selected=null else mode=0}
    PanelAlert(onDismissRequest={close()},title={
        Text(copyFor(if(mode==1)"파란 점이 보였어요" else "어젯밤 기록"))
    },confirmButton={DialogAction(onClick={close()}){Text(copyFor(if(pkg==null)"닫기" else "확인"))}},
    text={
        when {
            error -> Text(copyFor("기록을 읽을 수 없어요. 잠시 후 다시 확인해 주세요."))
            observations==null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            mode==2 -> {
                val result=observations.recap
                LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp)){
                    item{Text(copyFor("어제 오후 10시부터 오늘 오전 7시까지 남아 있는 기록이에요. 밤새 감시가 이어졌는지는 알 수 없어요."))}
                    if(result.links==0 && result.hides==0)item{Text(copyFor("확인된 기록이 없어요."))}
                    else {
                        item { Text(copyFor("자동으로 다시 숨긴 횟수")+" · "+result.hides,style=MaterialTheme.typography.titleMedium) }
                        item { Text(copyFor("감시 연결 확인")+" · "+result.links) }
                        result.lastHideAt?.let{time->item { Text(copyFor("마지막 자동 재적용")+" · "+dateText(c,time)) }}
                    }
                }
            }
            else -> {
                val rows=observations.rows
                val apps=remember(m.entries,m.discovered,m.candidates,m.applicationScope,rows){
                    val labels=linkedMapOf<String,String>()
                    rows.forEach{labels.putIfAbsent(it.packageName,it.label)}
                    m.entries.filter{it.identity.userId==0}.forEach{labels[it.identity.packageName]=it.label}
                    (m.appHistory+m.displayApps).forEach{labels[it.packageName]=it.label}
                    labels
                }
                if(pkg==null) {
                    val filtered=remember(apps,query){apps.keys.filter{it.contains(query.trim(),true)||apps.getValue(it).contains(query.trim(),true)}}
                    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        item{Text(copyFor("앱을 선택하면 최근 기록과 마지막 확인 결과를 볼 수 있어요. 실제로 어떤 앱이 파란 점을 띄웠는지는 알 수 없어요."))}
                        item{OutlinedTextField(query,{query=it},singleLine=true,label={Text(copyFor("앱 검색"))},modifier=Modifier.fillMaxWidth())}
                        if(filtered.isEmpty())item{Text(copyFor("확인된 기록이 없어요."))}
                        items(filtered,key={it}){name->AppLine(name,apps.getValue(name)){selected=name}}
                    }
                } else {
                    val last=HistoryInsights.last(rows,pkg,observations.now)
                    LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp)){
                        item{Text(apps[pkg]?:pkg,style=MaterialTheme.typography.titleMedium)}
                        item{Text(copyFor(HistoryInsights.status(m,pkg)))}
                        item{HorizontalDivider()}
                        last?.let{item{Text(dateText(c,it.at),style=MaterialTheme.typography.labelLarge)}}
                        item{Text(copyFor(HistoryInsights.message(last)))}
                        if(HistoryInsights.showWatch(m,pkg))
                            item{Text(copyFor(HistoryInsights.watch(m)),color=MaterialTheme.colorScheme.primary)}
                    }
                }
            }
        }
    })
}
