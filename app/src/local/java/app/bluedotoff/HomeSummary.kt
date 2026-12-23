package app.bluedotoff
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import app.bluedotoff.core.TargetState
import java.text.DateFormat
import java.util.Date

@Composable private fun Glyph(index:Int,tint:Color,dp:Int=20){
    Canvas(Modifier.size(dp.dp)){
        val u=size.width/24f
        fun p(x:Float,y:Float)=Offset(x*u,y*u)
        fun line(a:Float,b:Float,c:Float,d:Float)=drawLine(tint,p(a,b),p(c,d),2f*u,StrokeCap.Round)
        when(index){
          0->{drawCircle(tint,9.5f*u,style=Stroke(1.9f*u)); line(12f,6.6f,12f,12.1f);line(12f,12.1f,15.5f,14.3f)}
          1->drawPath(Path().apply {moveTo(u,12f*u);lineTo(6f*u,12f*u);lineTo(9f*u,4f*u);lineTo(14f*u,20f*u);lineTo(17.5f*u,12f*u);lineTo(23f*u,12f*u)},tint,style=Stroke(2f*u,cap=StrokeCap.Round,join=StrokeJoin.Round))
          2->{line(9.5f,5.5f,16f,12f);line(16f,12f,9.5f,18.5f)}
        }
    }
}
private data class PanelInk(val accent:Color,val fill:Color,val rule:Color)

@Composable private fun panelInk(style:HomeStyle):PanelInk {
    val c=MaterialTheme.colorScheme
    val dim=c.onSurfaceVariant
    val dark=c.surface.luminance()<.5
    val rawAccent=when(style){
        HomeStyle.YARD->if(dark)Color(0xffa8d7be) else Color(0xff26634d)
        HomeStyle.SEA->if(dark)Color(0xffafcfff) else Color(0xff24569f)
        HomeStyle.CAT->if(dark)Color(0xffffdf8d) else Color(0xff775319)
        else->c.primary
    }
    val tint=if(!dark && rawAccent.luminance()>.15f)lerp(rawAccent,Color.Black,.24f) else rawAccent
    val panel=rawAccent.copy(alpha=if(dark).09f else .075f).compositeOver(c.surface)
    val hair=dim.copy(alpha=if(dark).20f else .23f)
    return PanelInk(tint,panel,hair)
}

@Composable private fun Chevron()=Glyph(2,MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.80f),17)

@Composable private fun textWidth(): (String,TextStyle)->Int {
    val probe=rememberTextMeasurer(cacheSize=24)
    val base=LocalTextStyle.current
    return { s,fmt->probe.measure(s,style=base.merge(fmt),softWrap=false).size.width }
}

@Composable internal fun HomeCheckTime(style:HomeStyle,time:Long,failed:Boolean,previous:Boolean,
    reserveOnly:Boolean,show:Boolean,watch:()->Unit,progress:@Composable ()->Unit) {
    val context=LocalContext.current
    val locale=LocalConfiguration.current.locales[0]
    val now=lastCheckNow(time)
    val age=homeText(accessAge(time,now))
    val instant=Date(time)
    val clock=android.text.format.DateFormat.getTimeFormat(context).format(instant)
    val zone=java.time.ZoneId.systemDefault()
    val date=instant.toInstant().atZone(zone).toLocalDate()
    val today=java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val old=date!=today || time>now
    val stamp=when {
        !old->clock
        date==today.minusDays(1)->homeText("어제")+" "+clock
        else->DateFormat.getDateInstance(DateFormat.MEDIUM,locale).format(instant)+" "+clock
    }
    val value=if(time<=now && (failed||previous||!show))"$stamp · $age" else stamp
    val title=homeText("마지막 전체 확인")
    var dialog by remember(time){mutableStateOf(false)}
    if(dialog)PanelAlert(onDismissRequest={dialog=false},title={Text(title)},
        text={Text(DateFormat.getDateInstance(DateFormat.FULL,locale).format(instant)+"\n"+clock+
            if(time<=now)" · $age" else "")},
        confirmButton={DialogAction(onClick={dialog=false}){Text(homeText("확인"))}})
    val visible=if(reserveOnly)Modifier.alpha(0f).clearAndSetSemantics{} else Modifier
    Column(Modifier.fillMaxWidth()){
        CheckCells(style,value,show,old||failed||previous,reserveOnly,{dialog=true},watch,progress)
        if(failed)Text(homeText("최근 확인 실패"),visible.padding(top=4.dp),
            style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun CheckCells(style:HomeStyle,time:String,show:Boolean,expanded:Boolean,
    reserved:Boolean,openTime:()->Unit,watch:()->Unit,progress:@Composable ()->Unit={}) {
    val (tint,panel,hair)=panelInk(style)
    val fg=MaterialTheme.colorScheme.onSurface
    val dim=MaterialTheme.colorScheme.onSurfaceVariant
    val ty=MaterialTheme.typography
    val body=ty.bodyMedium.copy(fontWeight=FontWeight.Medium)
    val small=ty.bodySmall.copy(fontWeight=FontWeight.Medium)
    val bold=ty.titleMedium.copy(fontWeight=FontWeight.Bold,fontFeatureSettings="tnum")
    val number=body.copy(fontWeight=FontWeight.SemiBold)
    val width=textWidth()
    val shape=RoundedCornerShape(when(style){HomeStyle.CAT->23.dp; HomeStyle.CLASSIC->14.dp; HomeStyle.STATUS->18.dp;else->16.dp})
    val wordCheck=homeText("마지막 전체 확인")
    val wordWatch=homeText("백그라운드 감시")
    val leftSmall=homeText("전체 확인")
    val rightSmall=homeText("감시")
    val shortActive=homeText("작동 중")
    val detail=homeText("자세히 보기")
    val status=homeText("상태 보기")
    fun Modifier.action(clock:Boolean,click:()->Unit)=if(clock && reserved)alpha(0f).clearAndSetSemantics{}
        else clickable(role=Role.Button,onClickLabel=if(clock)detail else status,onClick=click)
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val density=LocalDensity.current
        fun px(units:Int)=with(density){units.dp.roundToPx()}
        val space=constraints.maxWidth
        val half=(space-px(1))/2
        val margin=if(half<px(160))10 else 12
        val usable=half-px(margin*2)-2
        // Use the pane, not the device width. Do not shrink the user’s chosen text size.
        val required=maxOf(width(time,bold),width(shortActive,bold))
        fun pick(long:String,alt:String,max:Int)=if(width(long,small)<=max)long else alt
        val check=pick(wordCheck,leftSmall,usable-px(23))
        val monitor=pick(wordWatch,rightSmall,usable-px(23))
        val fits=required+px(19)<=usable && maxOf(width(check,small),width(monitor,small))+px(23)<=usable
        val split=show && fits && !expanded
        @Composable fun Tile(clock:Boolean,box:Modifier) {
            val title=if(clock)check else monitor
            val value=if(clock)time else shortActive
            val touch:()->Unit=if(clock)openTime else watch
            Column(box.heightIn(min=52.dp).action(clock,touch).padding(horizontal=margin.dp,vertical=if(half<px(160))8.dp else 11.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Glyph(if(clock)0 else 1,tint,17)
                    Text(title,style=small,color=dim)
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(value,Modifier.weight(1f),style=bold,color=fg)
                    Chevron()
                }
            }
        }
        @Composable fun Full(clock:Boolean) {
            val value=if(clock)time else shortActive
            val description=if(clock)wordCheck else wordWatch
            val alt=if(clock)leftSmall else rightSmall
            val touch:()->Unit=if(clock)openTime else watch
            val pad=if(!show)0 else 12
            val textRoom=space-px(2*pad+19+8+8+17+7)
            val label=if(!show||width(description,body)+width(value,number)<=textRoom)description else alt
            val needTall=show && (width(leftSmall,body)+width(time,number)>textRoom-2 || width(rightSmall,body)+width(shortActive,number)>textRoom-2)
            val multi=needTall || width(label,body)+width(value,number)>textRoom-2
            val title=when { !multi->label; width(description,small)<=textRoom->description; else->alt }
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).action(clock,touch).padding(vertical=8.dp,horizontal=pad.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
              Glyph(if(clock)0 else 1,tint,19)
              if(!multi){
                Text(title,Modifier.weight(1f),style=body,color=fg)
                Text(value,style=number,color=tint)
              }else Column(Modifier.weight(1f)){
                Text(title,style=small,color=dim)
                Text(value,style=number,color=fg)
              }
              Chevron()
            }
        }
        // Progress overlays just the time. Keep the watch cell reachable and both cells in place.
        @Composable fun TimeSlot(modifier:Modifier=Modifier,content:@Composable ()->Unit){
            Box(modifier,contentAlignment=Alignment.CenterStart){
                content()
                if(reserved)Box(Modifier.fillMaxWidth().padding(horizontal=if(show)10.dp else 0.dp)){progress()}
            }
        }
        Column(Modifier.fillMaxWidth()){
          if(style.landscape&&show)Spacer(Modifier.height(if(half<px(160))4.dp else 7.dp))
          val backing=Modifier.fillMaxWidth().clip(shape).background(panel)
          if(split)Row(backing,verticalAlignment=Alignment.CenterVertically){
              TimeSlot(Modifier.weight(1f)){Tile(true,Modifier.fillMaxWidth())}
              VerticalDivider(Modifier.height(42.dp),color=hair)
              Tile(false,Modifier.weight(1f))
          } else if(show) Column(backing){
              TimeSlot{Full(true)}
              HorizontalDivider(Modifier.padding(horizontal=12.dp),color=hair)
              Full(false)
          }else {
              TimeSlot{Full(true)}
              HorizontalDivider(color=hair)
          }
        }
    }
}

@Composable internal fun RecentUse(style:HomeStyle,m:UiModel,history:()->Unit,hide:(String)->Unit){
    val apps=remember(m,style){m.appHistory.take(if(style==HomeStyle.CAT)3 else 1)}
    // A cached label is never a target for an action.
    val saved=m.savedRecent?.takeIf{apps.isEmpty() && !(m.historyAvailable&&m.discovered.isNotEmpty())}
    if(apps.isEmpty() && saved==null)return
    val (tint,_,hair)=panelInk(style)
    val fg=MaterialTheme.colorScheme.onSurface
    val dim=MaterialTheme.colorScheme.onSurfaceVariant
    val ty=MaterialTheme.typography
    val small=ty.bodySmall.copy(fontWeight=FontWeight.Medium)
    val body=ty.bodyMedium.copy(fontWeight=FontWeight.Medium)
    val action=ty.labelLarge.copy(fontWeight=FontWeight.Medium)
    val width=textWidth()
    val wordHistory=homeText("기록 보기")
    val wordHide=homeText("숨기기")
    val historyShort=homeText("기록")
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val space=constraints.maxWidth
        val density=LocalDensity.current
        fun px(units:Int)=with(density){units.dp.roundToPx()}
        @Composable fun ActivityLine(pkg:String,label:String,time:Long?,idx:Int,canHide:Boolean){
            val age=homeText(if(time==null)accessAge(null) else lastCheckAge(time))
            val ageLabel=if(UiText.catalogFor(LocalConfiguration.current.locales[0])==null)homeText("위치 사용") else homeText("위치")
            val ageLong=homeText("{0} 위치 사용").replace("{0}",age)
            val ageShort="$ageLabel · $age"
            val inset=if(space<px(328))0 else 14
            val iconSize=if(inset==0)28 else 32
            val gap=if(inset==0)8 else 12
            val inner=space-px(2*inset+iconSize+gap)
            val nameStyle=if(inset==0)body.copy(fontWeight=FontWeight.SemiBold) else ty.titleMedium.copy(fontWeight=FontWeight.SemiBold)
            val labelWidth=width(label,nameStyle)
            val minLabel=maxOf(minOf(labelWidth,px(185)),width(ageLabel,small),width(age,small))
            val arrowRoom=px(17+8)
            val actionWidth=maxOf(px(64),width(wordHide,action)+px(24))
            val below=canHide && minLabel+px(12)+actionWidth>inner
            val wholeRowLink=!canHide || below
            val actionText=when{
               canHide || idx>0 -> ""
               width(wordHistory,action)+px(5)+arrowRoom+minLabel<=inner -> wordHistory
               width(historyShort,action)+px(5)+arrowRoom+minLabel<=inner -> historyShort
               else->""
            }
            val budget=if(canHide)inner-(if(below)arrowRoom else actionWidth+px(8)) else inner-arrowRoom-(if(actionText=="")0 else width(actionText,action)+px(5))
            val ageText=when {
                saved!=null->ageLong+" · "+homeText("마지막 확인 기준")
                width(ageLong,small)<=budget-2->ageLong
                width(ageShort,small)<=budget-2->ageShort
                width(ageLabel,small)<=budget-2 && width(age,small)<=budget-2->ageLabel+"\n"+age
                else->ageShort
            }
            val link=Modifier.clickable(role=Role.Button,onClickLabel=wordHistory,onClick=history)
            @Composable fun Hide(){
                TextButton(enabled=m.canOperate&&!m.busy,modifier=Modifier.heightIn(min=48.dp),
                    contentPadding=PaddingValues(horizontal=12.dp),colors=ButtonDefaults.textButtonColors(contentColor=tint),onClick={hide(pkg)}){
                    Text(wordHide,style=action)
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal=inset.dp)){
                Row(Modifier.fillMaxWidth().heightIn(min=58.dp).then(if(wholeRowLink)link else Modifier).padding(vertical=if(inset==0)3.dp else 7.dp),
                   verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Row(Modifier.weight(1f).then(if(!wholeRowLink)link.heightIn(min=48.dp)else Modifier),verticalAlignment=Alignment.CenterVertically,
                      horizontalArrangement=Arrangement.spacedBy(gap.dp)){
                        AppIcon(pkg,label,iconSize)
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(1.dp)){
                            Text(label,style=nameStyle,color=fg,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(ageText,style=small,color=dim)
                        }
                    }
                    if(canHide){if(!below)Hide() else Chevron()}else if(actionText!="")HistoryLink(actionText,tint,action)else Chevron()
                }
                if(below)Box(Modifier.align(Alignment.End)){Hide()}
            }
        }

        Column(Modifier.fillMaxWidth()){
            saved?.let{ActivityLine(it.packageName,it.label,it.time,0,false)}
            apps.forEachIndexed{idx,app->
                if(idx>0)HorizontalDivider(color=hair)
                val canHide=idx==0 && m.canActFromHistory(app) && m.entries.none{
                    it.enabled && it.identity.packageName==app.packageName && it.state==TargetState.APPLIED && it.settlingVerified
                }
                ActivityLine(app.packageName,app.label,app.access.latest,idx,canHide)
            }
        }
    }
}

@Composable private fun HistoryLink(label:String,tint:Color,style:TextStyle) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
        Text(label,color=tint,style=style)
        Chevron()
    }
}
