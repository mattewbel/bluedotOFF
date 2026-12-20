package app.bluedotoff

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bluedotoff.core.Entry
import app.bluedotoff.core.TargetState

/** Only fresh, verified entries may be reduced to a tile. Other results always have an explicit label. */
internal fun canTile(e: Entry, o: HomeOverview) = o.current && e.enabled &&
    !e.restoreRequested && !o.pending(e) && e.state == TargetState.APPLIED && e.settlingVerified

@Composable internal fun ThemeEntries(style: HomeStyle, m: UiModel, o: HomeOverview,
    select: (String) -> Unit, edit: () -> Unit, icon: @Composable (String,String,Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val cat = style == HomeStyle.CAT
    val sea = style == HomeStyle.SEA
    val light = cs.surface.luminance() > .5f
    val catTray = if(light) Color(0xFFEFECE4) else Color(0xFF302D28)
    var grid by rememberSaveable(style) { mutableStateOf(sea) }
    var expanded by rememberSaveable(style) { mutableStateOf(!cat) }
    val rows = remember(m) { m.registeredDisplayEntries }
    val (urgent, quiet) = remember(rows, o) { rows.partition { !canTile(it,o) } }
    val scale=LocalDensity.current.fontScale
    val large = scale >= 1.30f
    val showSwitch = sea && expanded && quiet.isNotEmpty()
    // Only fold settled entries. Never remove an outstanding action or attempt
    // to represent a cached result with the icon-only verified grid.
    val priority=remember(rows,o){ rows.filter { e ->
        !e.enabled || e.restoreRequested || o.pending(e) || e.state!=TargetState.APPLIED || !e.settlingVerified
    }}
    val canFold=priority.size<rows.size

    @Composable fun Line(e: Entry,divider:Boolean) {
        val name = e.identity.packageName
        val status=o.status(e)
        // A fresh scan invalidates current status. Only qualify a prior, definite reset,
        // never infer one from a retry, a firmware check, or an unreadable record.
        val lastReset = (cat || sea) && status=="마지막 확인 기준" && e.needsReapply &&
            e.state in listOf(TargetState.NEEDS_REAPPLY_BOOT,TargetState.NEEDS_REAPPLY_POLICY,TargetState.NEEDS_REAPPLY_UPDATE)
        val caption=if(lastReset)homeText("재적용 필요")+" · "+homeText(status) else homeText(status)
        val tint = when{
            sea && m.needsReapply(e) -> if(light) Color(0xff1d51bf) else Color(0xffa6caff)
            m.needsReapply(e) || e.restoreRequested -> cs.primary
            else -> cs.onSurfaceVariant
        }
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { select(name) }
            .padding(start=if(sea)0.dp else 14.dp,end=4.dp,top=11.dp,bottom=11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.clearAndSetSemantics{}){icon(name,e.label,36)}
            val stacked = large || caption.length>12 || e.label.length>10
            Column(Modifier.weight(1f)) {
                Text(e.label, style = MaterialTheme.typography.titleSmall)
                if(stacked) Text(caption, style = MaterialTheme.typography.bodySmall,color = tint)
            }
            if(!stacked) Text(caption,Modifier.weight(1.15f),style=MaterialTheme.typography.labelMedium,color=tint,textAlign=TextAlign.End)
            Text("›",Modifier.clearAndSetSemantics {}, color=cs.onSurfaceVariant,fontSize=21.sp)
        }
        if(divider)HorizontalDivider(Modifier.padding(start=if(sea)46.dp else 60.dp),color=cs.outlineVariant.copy(alpha=.6f))
    }
    @Composable fun Controls() {
        TextButton(onClick=edit, enabled=!m.busy) { Text(homeText("편집")) }
        if(showSwitch){
            Row(Modifier.selectableGroup().clip(RoundedCornerShape(15.dp)).background(cs.surfaceContainerHighest)){
                for(showGrid in listOf(true,false)){
                    val action=homeText(if(showGrid)"앱 서랍" else "목록 보기")
                    val chosen=grid==showGrid
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(13.dp))
                        .background(if(chosen)cs.primaryContainer else Color.Transparent)
                        .selectable(chosen,role=Role.RadioButton){grid=showGrid}
                        .semantics{contentDescription=action},contentAlignment=Alignment.Center){
                        val ink=if(chosen)cs.onPrimaryContainer else cs.onSurfaceVariant
                        Canvas(Modifier.size(19.dp)){
                            val d=size.width
                            if(showGrid) repeat(4){i->
                                drawRoundRect(ink,Offset((i%2)*d*.56f,(i/2)*d*.56f),Size(d*.44f,d*.44f),CornerRadius(d*.1f))
                            } else repeat(3){i->
                                val y=d*(i*.36f+.14f)
                                drawCircle(ink,d*.075f,Offset(d*.08f,y))
                                drawLine(ink,Offset(d*.30f,y),Offset(d*.97f,y),d*.105f,StrokeCap.Round)
                            }
                        }
                    }
                }
            }
        }
    }
    val toggle=homeText(if(expanded)"등록한 앱 접기" else "등록한 앱 펼치기")
    // Inactive installations and failed restores can remain visible for review.
    val title=homeText(if(rows.size==o.total)"등록한 앱 · ${o.total}개" else "등록한 앱")
    @Composable fun Heading(modifier:Modifier){
        Row(modifier.heightIn(min=if(cat && !expanded) 56.dp else 54.dp).clip(RoundedCornerShape(12.dp))
            .then(if(canFold) Modifier.clickable(onClickLabel=toggle,role=Role.Button){expanded=!expanded} else Modifier)
            .padding(start=if(cat) 8.dp else if(sea) 0.dp else 12.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(9.dp)){
            if(cat && canFold && !expanded && scale<=1.05f && rows.size>=2 && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=360 &&
                (androidx.compose.ui.platform.LocalContext.current.resources.configuration.locales[0].language=="ko" ||
                    androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=500)){
                Row(Modifier.clearAndSetSemantics{},horizontalArrangement=Arrangement.spacedBy((-9).dp)){
                    rows.take(3).forEachIndexed{index,it->
                        Box(Modifier.zIndex(3f-index).size(36.dp).background(catTray, RoundedCornerShape(10.dp))
                            .padding(2.dp),contentAlignment=Alignment.Center){
                            icon(it.identity.packageName,it.label,32)
                        }
                    }
                }
            }
            // Keep the count and its Korean unit together at narrow widths.
            val groupedTitle=title.replace(Regex("(\\d+)개"),"$1\u2060개")
            Text(groupedTitle,Modifier.weight(1f,fill=false).clearAndSetSemantics {
                text=androidx.compose.ui.text.AnnotatedString(title)
            },style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            val ink=cs.onSurfaceVariant
            if(canFold)Canvas(Modifier.size(14.dp)){
                val y=if(expanded) .68f else .32f
                for(x in listOf(.08f,.92f))drawLine(ink,Offset(size.width*x,size.height*y),
                    Offset(center.x,size.height*(1f-y)),2.dp.toPx(),StrokeCap.Round)
            }
        }
    }
    val showGrid=showSwitch&&grid
    val pinned=when {
        !expanded -> priority
        showGrid -> urgent
        else -> urgent+quiet
    }
    Surface(color=if(cat) catTray else if(sea) cs.surface else cs.surfaceContainer,
        shape=RoundedCornerShape(if(cat) 28.dp else 20.dp),
        border=if(cat || sea) null else BorderStroke(1.dp,cs.outlineVariant.copy(alpha=.68f))) {
        Column(Modifier.fillMaxWidth()) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top=4.dp,end=8.dp,bottom=4.dp)){
                if(showSwitch && (scale>1.1f || maxWidth<328.dp || androidx.compose.ui.platform.LocalContext.current.resources.configuration.locales[0].language!="ko")){
                    Column(Modifier.fillMaxWidth()){
                        Heading(Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically){Controls()}
                    }
                }else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Heading(Modifier.weight(1f));Controls()
                }
            }
            if(pinned.isNotEmpty()||showGrid){
                HorizontalDivider(color=cs.outlineVariant)
                BoxWithConstraints(Modifier.fillMaxWidth()){
                    val columns=((maxWidth-ScrollbarWidth).value / (78f*scale.coerceIn(1f,1.44f))).toInt().coerceIn(2,6)
                    val groups=remember(quiet,columns,showGrid){if(showGrid)quiet.chunked(columns) else emptyList()}
                    val scroll=rememberLazyListState()
                    val count=pinned.size+groups.size
                    // A restored list must not jump to the top every time Home is composed.
                    var layout by rememberSaveable { mutableStateOf("$grid/$expanded/$columns") }
                    LaunchedEffect(grid,expanded,columns){
                        val current="$grid/$expanded/$columns"
                        if(layout!=current){scroll.scrollToItem(0);layout=current}
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max=if(expanded)460.dp else 236.dp)
                        .padding(end=ScrollbarWidth),state=scroll){
                        items(pinned,key={"${it.identity.userId}:${it.identity.packageName}"}){Line(it,showGrid || it!=pinned.last())}
                        items(groups,key={"tile:${it.first().identity.userId}:${it.first().identity.packageName}"}) { line ->
                            Row(Modifier.fillMaxWidth().padding(start=10.dp)) {
                                line.forEach { e ->
                                    val pkg=e.identity.packageName
                                    val state=homeText(o.status(e))
                                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                        .clickable(role=Role.Button){select(pkg)}
                                        .semantics { stateDescription=state }
                                        .padding(horizontal=3.dp,vertical=12.dp),
                                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(7.dp)){
                                        Box(Modifier.clearAndSetSemantics{}){icon(pkg,e.label,42)}
                                        Text(e.label,style=MaterialTheme.typography.labelMedium,textAlign=TextAlign.Center,
                                            maxLines=2,overflow=TextOverflow.Ellipsis)
                                    }
                                }
                                repeat(columns-line.size){ Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    ListScrollbar(scroll,count,Modifier.matchParentSize())
                }
            }
        }
    }
}
