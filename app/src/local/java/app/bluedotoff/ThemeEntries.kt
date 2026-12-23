package app.bluedotoff

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bluedotoff.core.Entry
import app.bluedotoff.core.TargetState

@Composable internal fun ThemeEntries(style: HomeStyle, m: UiModel, o: HomeOverview,
    select: (String) -> Unit, edit: () -> Unit, icon: @Composable (String,String,Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val cat = style == HomeStyle.CAT
    val landscape = style.landscape
    val light = cs.surface.luminance() > .5f
    val catTray = if(light) Color(0xFFEFECE4) else Color(0xFF302D28)
    var expanded by rememberSaveable(style) { mutableStateOf(true) }
    val rows = remember(m) { m.registeredDisplayEntries }
    val scale=LocalDensity.current.fontScale
    val large = scale >= 1.30f
    // Collapsing the list must keep rows that need attention in view.
    val priority=remember(rows,o){ rows.filter(o::keepWhenFolded) }
    val canFold=priority.size<rows.size
    val showAll=expanded || !canFold

    // The scroll indicator occupies the trailing 20 dp. Balance the leading inset
    // against that same area plus the optical inset of the chevron.
    val gutter=ScrollbarWidth+2.dp
    @Composable fun Line(e: Entry,divider:Boolean) {
        val name = e.identity.packageName
        val status=o.status(e)
        // A fresh scan invalidates current status. Only qualify a prior, definite reset,
        // never infer one from a retry, a firmware check, or an unreadable record.
        val lastReset = (cat || landscape) && status=="마지막 확인 기준" && e.needsReapply &&
            e.state in listOf(TargetState.NEEDS_REAPPLY_BOOT,TargetState.NEEDS_REAPPLY_POLICY,TargetState.NEEDS_REAPPLY_UPDATE)
        val caption=if(lastReset)homeText("재적용 필요")+" · "+homeText(status) else homeText(status)
        val tint = when{
            style==HomeStyle.SEA && m.needsReapply(e) -> if(light) Color(0xff1d51bf) else Color(0xffa6caff)
            m.needsReapply(e) || e.restoreRequested -> cs.primary
            else -> cs.onSurfaceVariant
        }
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { select(name) }
            .padding(start=gutter,end=0.5.dp,top=11.dp,bottom=11.dp),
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
        if(divider)HorizontalDivider(Modifier.padding(start=gutter+46.dp),color=cs.outlineVariant.copy(alpha=.6f))
    }
    val toggle=homeText(if(expanded)"등록한 앱 접기" else "등록한 앱 펼치기")
    // Inactive installations and failed restores can remain visible for review.
    val title=homeText(if(rows.size==o.total)"등록한 앱 · ${o.total}개" else "등록한 앱")
    @Composable fun Heading(modifier:Modifier){
        Row(modifier.heightIn(min=if(cat && !expanded) 56.dp else 54.dp).clip(RoundedCornerShape(12.dp))
            .then(if(canFold) Modifier.clickable(onClickLabel=toggle,role=Role.Button){expanded=!expanded} else Modifier)
            .padding(start=gutter-0.5.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically,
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
    val displayed=if(showAll)rows else priority
    Surface(color=if(cat) catTray else if(landscape) cs.surface else cs.surfaceContainer,
        shape=RoundedCornerShape(if(cat) 28.dp else 20.dp),
        border=if(cat) null else BorderStroke(1.dp,cs.outlineVariant.copy(alpha=.68f))) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(top=4.dp,end=if(large)9.dp else 4.dp,bottom=4.dp),
                verticalAlignment=Alignment.CenterVertically){
                Heading(Modifier.weight(1f))
                TextButton(onClick=edit,enabled=!m.busy){ Text(homeText("편집")) }
            }
            if(displayed.isNotEmpty()){
                HorizontalDivider(color=cs.outlineVariant)
                Box(Modifier.fillMaxWidth()){
                    val scroll=rememberLazyListState()
                    var wasExpanded by rememberSaveable { mutableStateOf(expanded) }
                    LaunchedEffect(expanded){
                        if(wasExpanded!=expanded){scroll.scrollToItem(0);wasExpanded=expanded}
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max=if(showAll)460.dp else 236.dp)
                        .padding(end=ScrollbarWidth),state=scroll){
                        items(displayed,key={"${it.identity.userId}:${it.identity.packageName}"}){Line(it,it!=displayed.last())}
                    }
                    ListScrollbar(scroll,displayed.size,Modifier.matchParentSize())
                }
            }
        }
    }
}
