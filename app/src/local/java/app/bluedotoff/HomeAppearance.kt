@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package app.bluedotoff

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class HomeStyle(val id: String, val label: String) {
    CLASSIC("classic", "클래식"), STATUS("status", "상태 중심"), SEA("sea", "윤슬"), CAT("cat", "고양이"), YARD("yard", "장독대");

    val landscape get() = this == SEA || this == YARD

    companion object {
        fun saved(context: Context): HomeStyle? {
            val id = context.getSharedPreferences(HolidayIcon.PREFERENCES, 0).getString("home", null) ?: return null
            return entries.firstOrNull { it.id == id } ?: CLASSIC
        }
    }
}
internal enum class HomeScene { RETURNED, CHECKING, HIDDEN, EMPTY, IDLE }

internal fun homeScene(m: UiModel, overview: HomeOverview = HomeOverview(m)): HomeScene = when {
    m.journalProblem || overview.direct.isNotEmpty() -> HomeScene.IDLE
    m.welcomeHome(overview) -> HomeScene.EMPTY
    overview.refreshing -> HomeScene.CHECKING
    overview.manual > 0 -> HomeScene.RETURNED
    overview.retrying -> HomeScene.CHECKING
    overview.current && overview.total > 0 && overview.confirmed == overview.total -> HomeScene.HIDDEN
    else -> HomeScene.IDLE
}

/** Separate preferences, never used as a prerequisite for setup, recovery, or an operation. */
internal class Appearance(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(HolidayIcon.PREFERENCES, 0)
    private val saved = HomeStyle.saved(app)
    var style by mutableStateOf(saved ?: HomeStyle.CLASSIC)
        private set
    var firstChoice by mutableStateOf(saved == null)
        private set

    fun choose(value: HomeStyle) {
        prefs.edit { putString("home", value.id) }
        val changed = style != value
        style = value
        firstChoice = false
        if (changed) StatusWidget.update(app)
    }

}

// The app update row follows the artwork. Only notices above it interrupt the sky.
internal fun UiModel.unbrokenSky() = !journalProblem && !firmwareNotice &&
    updateCard==null && !pairingExpired && compatibility!=app.bluedotoff.core.SetupFlow.OS_CHANGED &&
    compatibility!=app.bluedotoff.adb.AutoBlocker.MESSAGE &&
    !(backgroundWatch && !watchRunning && !(watchStarting && watchDebuggingReady))

/** A dim reflection is only appropriate for an intact, previously verified set.
 * Keep failed checks, recovery notices, and unconfirmed records in their own states. */
internal fun UiModel.canShowLastSea(overview: HomeOverview): Boolean =
    !connected && !journalProblem && !lastCheckFailed && !readRetryInterrupted && !busy &&
        !firmwareNotice && !pairingExpired && !(backgroundWatch && !watchRunning) &&
        overview.total > 0 && overview.confirmed == overview.total && overview.direct.isEmpty() &&
        homeScene(this,overview) == HomeScene.IDLE

internal val LocalAppearance = staticCompositionLocalOf<Appearance?> { null }

@Composable internal fun homeText(label: String) = UiText.text(LocalContext.current, label)
@Composable internal fun PeekingMark(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.peek_symbol), null, modifier)
}

// Monochrome peeking mark from the illustrated headers. Eye openings show the sky.
@Composable internal fun IllustratedMark(ink:Color,modifier:Modifier) {
    Canvas(modifier) {
        val u=size.minDimension/22f
        val head=Path().apply {
            fillType=PathFillType.EvenOdd
            moveTo(3f*u,14f*u)
            cubicTo(2f*u,2f*u,20f*u,2f*u,19f*u,14f*u)
            close()
            for(x in listOf(10f,14f))addRoundRect(androidx.compose.ui.geometry.RoundRect(
                x*u,9f*u,(x+2f)*u,13f*u,androidx.compose.ui.geometry.CornerRadius(u)))
        }
        drawPath(head,ink)
        drawCircle(ink,1.3f*u,Offset(18.5f*u,5f*u))
        drawLine(ink,Offset(1.5f*u,16.6f*u),Offset(20.5f*u,16.6f*u),1.45f*u,StrokeCap.Round)
    }
}

@Composable internal fun FirstThemeChoice() {
    val appearance = LocalAppearance.current ?: return
    if (!appearance.firstChoice) return
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking) ThemePickerDialog(appearance) { picking = false }
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { picking = true }) { Text(homeText("테마 둘러보기")) }
        TextButton(onClick = { appearance.choose(appearance.style) }) { Text(homeText("나중에")) }
    }
}

internal fun catSky(dark: Boolean) = if (dark) Color(0xffefb952) else Color(0xffffe497)

@Composable private fun Signal(scene: HomeScene) {
    val color = MaterialTheme.colorScheme.primary
    if (scene == HomeScene.RETURNED) PeekingMark(Modifier.size(72.dp))
    else Canvas(Modifier.size(72.dp)) {
        val r = size.minDimension / 2f
        val pen = r * .105f
        drawCircle(color.copy(alpha = .10f), r)
        fun p(x: Float, y: Float) = Offset(center.x + r*x, center.y + r*y)
        fun line(a: Offset, b: Offset) = drawLine(color, a, b, pen, StrokeCap.Round)
        when (scene) {
            HomeScene.HIDDEN -> { line(p(-.44f,0f),p(-.11f,.32f)); line(p(-.11f,.32f),p(.46f,-.31f)) }
            HomeScene.CHECKING -> {
                drawCircle(color, r*.6f, style = Stroke(pen*.75f))
                line(center,p(0f,-.35f));line(center,p(.26f,.14f))
            }
            HomeScene.EMPTY -> { line(p(-.4f,0f),p(.4f,0f));line(p(0f,-.4f),p(0f,.4f)) }
            else -> for(i in -1..1)drawCircle(color,r*.1f,p(.36f*i,0f))
        }
    }
}

@Composable internal fun homeActionsFit(width:Int):Boolean {
    // Add uses 20+6+2×10 dp, Restore 18+6+2×8 dp. Allow for pixel rounding.
    val measurer=androidx.compose.ui.text.rememberTextMeasurer()
    val type=MaterialTheme.typography.titleMedium.copy(fontWeight=FontWeight.Bold)
    val density=LocalDensity.current
    val space=(width-with(density){10.dp.roundToPx()})/2
    fun fits(text:String)=measurer.measure(text,type,softWrap=false).size.width+
        with(density){48.dp.roundToPx()}<=space
    return fits(homeText("앱 추가")) && fits(homeText("앱 복원"))
}

@Composable internal fun LargeIllustratedActions(add:@Composable ()->Unit, restore:@Composable ()->Unit) {
    // Match each existing layout: Restore first in a row, Add first in a column.
    BoxWithConstraints(Modifier.fillMaxWidth()){
        if(homeActionsFit(constraints.maxWidth)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Box(Modifier.weight(1f)){restore()}
                Box(Modifier.weight(1f)){add()}
            }
        }else Column(verticalArrangement=Arrangement.spacedBy(6.dp)){add();restore()}
    }
}

/** Illustrations are decorative. Headline and counts use the same decision as Classic. */
@Composable internal fun IllustratedStatus(style: HomeStyle, m: UiModel, overview: HomeOverview, sky:SeaLight?,
                                          offlineArt:Boolean, compactViewport:Dp?) {
    val summary=if(style.landscape && LocalDensity.current.fontScale>=1.3f &&
        androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<=360 &&
        overview.needsCheck && !overview.current && overview.total>0) "${overview.confirmed}개 숨김 기록"
        else overview.summary
    HomeArtwork(style,homeScene(m,overview),overview.headline,summary,ValueAnimator.areAnimatorsEnabled(),sky,
        offlineArt=offlineArt,compactViewport=compactViewport,previous=overview.previous,total=overview.total)
}

// Keep the existing Korean word balancing identical in measurement and in the visible label.
private fun TextMeasurer.wrapped(value:String, typography:TextStyle, width:Int, balanceLastLine:Boolean):String {
    if (' ' !in value || value.none { it in '가'..'힣' }) return value
    val lines = mutableListOf<String>()
    var line = ""
    for (word in value.split(" ")) {
        val next = if (line.isEmpty()) word else "$line $word"
        if (line.isNotEmpty() && measure(next, style = typography, softWrap = false).size.width > width) {
            lines.add(line)
            line = word
        } else line = next
    }
    // A single word on the last line is especially distracting on the first visit.
    // Rebalance only if neither line gets longer than the available width.
    if(balanceLastLine && lines.isNotEmpty() && ' ' !in line && ' ' in lines.last()){
        val previous=lines.last()
        val moved=previous.substringAfterLast(' ')+" "+line
        if(measure(moved,style=typography,softWrap=false).size.width<=width){
            lines[lines.lastIndex]=previous.substringBeforeLast(' ')
            line=moved
        }
    }
    return (lines + line).joinToString("\n")
}

/** Only the real label enters the layout and accessibility tree. Reserve enough space
 * for the three common outcomes in this locale. Warnings and larger counts can still grow. */
@Composable internal fun HomeLine(total:Int, title:Boolean, typography:TextStyle,
                                  balance:Boolean, bottom:Boolean=false, content:@Composable ()->Unit) {
    if(total<=0) { content(); return }
    val context=LocalContext.current
    val locale=androidx.compose.ui.platform.LocalConfiguration.current.locales
    val labels=remember(total,title,locale,context) {
        val variants=if(title)listOf("모두 숨겨졌어요","지난번엔 모두 숨겨졌어요","다시 확인할 앱이 있어요")
            else listOf("등록 앱 ${total}개 확인 완료","등록 앱 ${total}개","마지막 확인 때 ${total}개 숨김")
        variants.map { UiText.text(context,it) }
    }
    val measurer=rememberTextMeasurer()
    val density=LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width=constraints.maxWidth
        val reserve=remember(width,typography,measurer,labels,balance) {
            val limits=Constraints(maxWidth=width)
            labels.maxOf { value ->
                val text=if(balance)measurer.wrapped(value,typography,width,true) else value
                measurer.measure(text,style=typography,constraints=limits).size.height
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min=with(density){reserve.toDp()}),
            contentAlignment=if(bottom)Alignment.BottomStart else if(title)Alignment.CenterStart else Alignment.TopStart) {
            content()
        }
    }
}

@Composable internal fun ArtworkText(label: String, ink: Color, align: TextAlign, typography: TextStyle,
                                     balanceLastLine: Boolean = true) {
    val value = homeText(label)
    if (' ' !in value || value.none { it in '가'..'힣' }) {
        Text(value, Modifier.fillMaxWidth(), color = ink, textAlign = align, style = typography)
        return
    }
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val copy = remember(value, width, measurer, typography, balanceLastLine) {
            measurer.wrapped(value, typography, width, balanceLastLine)
        }
        // Keep the natural spoken label without removing Text's layout and accessibility actions.
        val accessible = if (copy == value) Modifier else Modifier.semantics {
            text = androidx.compose.ui.text.AnnotatedString(value)
        }
        Text(copy, Modifier.fillMaxWidth().then(accessible),
            color = ink, textAlign = align, style = typography)
    }
}

@Composable internal fun HomeArtwork(style: HomeStyle, scene: HomeScene, headline: String, summary: String?, motion: Boolean,
                                    sky: SeaLight? = null, offlineArt:Boolean=false, compactViewport:Dp?=null, previous:Boolean=false, total:Int=0) {
    val dark = isSystemInDarkTheme()
    val big = LocalDensity.current.fontScale >= 1.3f
    val colors = MaterialTheme.colorScheme
    @Composable fun Copy(ink: Color, align: TextAlign, modifier: Modifier = Modifier) {
        Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            val titleStyle=(when {
                    style.landscape -> MaterialTheme.typography.titleLarge.copy(
                        fontSize=if(style==HomeStyle.SEA && total>0)23.sp else 25.sp,
                        lineHeight=31.sp,letterSpacing=(-.65).sp)
                    style==HomeStyle.CAT && !big -> MaterialTheme.typography.headlineLarge.copy(fontSize=31.sp,lineHeight=39.sp,letterSpacing=(-.75).sp)
                    big -> MaterialTheme.typography.titleLarge
                    else -> MaterialTheme.typography.headlineSmall
                }).copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Heading, fontWeight=FontWeight.Bold)
            HomeLine(total,true,titleStyle,balance=true,bottom=style==HomeStyle.SEA) {
                ArtworkText(headline,ink,align,titleStyle)
            }
            summary?.let {
                val bodyStyle=(if(style==HomeStyle.CAT)MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium)
                    .copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Heading)
                HomeLine(total,false,bodyStyle,balance=true) {
                    ArtworkText(it,ink.copy(alpha=if(style.landscape)1f else .88f),align,bodyStyle)
                }
            }
        }
    }
    when (style) {
        HomeStyle.STATUS -> Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if(big)4.dp else 12.dp)) {
            val diameter=if(big)62.dp else 72.dp
            Box(Modifier.size(diameter),contentAlignment=Alignment.Center) {
                if(previous) LastCheckStatus(Modifier.size(diameter)) else Signal(scene)
                if(LocalFestive.current && scene!=HomeScene.RETURNED) {
                    Decoration(R.drawable.winter_status,Modifier.requiredSize(diameter*1.126f))
                    Decoration(R.drawable.winter_shine,Modifier.requiredSize(diameter*3.24f,diameter*.90f))
                }
            }
            Copy(colors.onSurface, TextAlign.Center)
        }
        HomeStyle.YARD -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Anchor the pots at the bottom. Let the plain sky grow with the copy.
            val height=maxWidth*(295f/390f) - 68.dp
            val reserve=maxWidth*(if(LocalDensity.current.fontScale>=1.2f)167f/390f else 153f/390f)
            Box(Modifier.fillMaxWidth().heightIn(min=height.coerceAtLeast(0.dp)).then(yardLayer(previous,false,scene==HomeScene.RETURNED))){
                Copy(yardInk(dark),TextAlign.Start,Modifier.padding(start=22.dp,end=22.dp,top=7.dp,bottom=reserve))
            }
        }
        HomeStyle.SEA -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val light=sky ?: seaLight(scene,dark,motion)
            val ink=if(previous)Color.White else light.ink.value
            val textScale=LocalDensity.current.fontScale
            val left=if(maxWidth<355.dp || big)14.dp else 20.dp
            val unit=maxWidth/392f
            val cut=if(sky!=null || (compactViewport!=null && compactViewport<650.dp) || total>0)68f else 0f
            val compactShip=textScale>=1.15f || maxWidth<345.dp ||
                androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language!="ko"
            // Anchor the water and the artwork at the bottom. Only the plain sky
            // expands for longer labels, independently of the connection status.
            Box(Modifier.fillMaxWidth()) {
                if(previous){
                    LastCheckSea(Modifier.matchParentSize().background(Color(0xff172746)))
                    if(LocalFestive.current)Decoration(R.drawable.winter_sea_previous,Modifier.matchParentSize(),Alignment.BottomEnd)
                }else{
                    YoonseulArt(scene,light,Modifier.matchParentSize(),cut,offlineArt,motion)
                    if(LocalFestive.current && scene==HomeScene.HIDDEN) Decoration(R.drawable.winter_sea_current,
                        Modifier.matchParentSize().then(if(compactShip)Modifier.padding(start=unit*110f) else Modifier),Alignment.BottomEnd)
                    else if(LocalFestive.current)WinterLights(Modifier.matchParentSize())
                }
                Box(Modifier.fillMaxWidth().heightIn(min=unit*(224f-cut))
                    .padding(top=if(big)7.dp else 12.dp,bottom=unit*(if(big)68f else 76f)),
                    contentAlignment=Alignment.CenterStart){
                    Copy(ink,TextAlign.Start,Modifier.fillMaxWidth(if(total==0).655f else if(big).58f else .608f)
                        .padding(start=left,end=4.dp))
                }
            }
        }
        HomeStyle.CAT -> Column(Modifier.fillMaxWidth().background(catSky(dark))) {
            val edge=if(scene==HomeScene.EMPTY && !big)36.dp else 12.dp
            Copy(Color(0xff241f1f), TextAlign.Center, Modifier.padding(top = if(big)2.dp else 10.dp, start = edge, end = edge))
            Box {
                Box(Modifier.matchParentSize().padding(top = 1.dp),contentAlignment=Alignment.BottomCenter) {
                    Spacer(Modifier.fillMaxWidth().fillMaxHeight(.085f).background(colors.surface))
                }
                // KittenArt fits uniformly and centers its paws against the surface.
                val screen=androidx.compose.ui.platform.LocalConfiguration.current
                val short=screen.screenHeightDp<680 && LocalDensity.current.fontScale>=1.25f
                val frame=if(big || short) Modifier.fillMaxWidth().height(when{
                    short && LocalDensity.current.fontScale>=1.6f -> 80.dp
                    short || screen.screenWidthDp<360 -> 96.dp
                    else -> 114.dp
                })
                    else Modifier.fillMaxWidth().aspectRatio(392f/172f)
                if(previous){
                    BoxWithConstraints(frame,contentAlignment=Alignment.BottomCenter){
                        val width=minOf(maxWidth*.85f,maxHeight*(300f/165f))
                        LastCheckCat(Modifier.width(width).aspectRatio(300f/165f))
                    }
                }else KittenArt(scene,dark,frame,motion)
                if(LocalFestive.current) when {
                    previous -> Decoration(R.drawable.winter_cat_previous,Modifier.matchParentSize(),Alignment.BottomCenter)
                    scene==HomeScene.HIDDEN -> Decoration(R.drawable.winter_cat_current,Modifier.matchParentSize(),Alignment.BottomCenter)
                    else -> WinterLights(Modifier.matchParentSize(),cat=true)
                }
            }
        }
        else -> Unit
    }
}
