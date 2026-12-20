@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.bluedotoff

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

internal fun homeColors(base:ColorScheme, dark:Boolean, home:HomeStyle) = when(home) {
        HomeStyle.CAT -> base.copy(surface=if(dark)Color(0xff1b1c21) else Color(0xfffffefa),
            secondaryContainer=if(dark)Color(0xff534328) else Color(0xffffefbf),
            onSecondaryContainer=if(dark)Color(0xffffe5ae) else Color(0xff332508),
            primaryContainer=if(dark)Color(0xff5c4215) else Color(0xffffde94),
            onPrimaryContainer=if(dark)Color(0xffffebc2) else Color(0xff372708),
            primary=if(dark)Color(0xffffdf87) else Color(0xff201f25),
            onPrimary=if(dark)Color(0xff281e12) else Color.White)
        HomeStyle.CLASSIC -> base
        HomeStyle.SEA -> base.copy(surface=if(dark) Color(0xff101824) else Color(0xfffafcfe),
            surfaceContainer=if(dark)Color(0xff1e293c) else Color(0xffedf1f7),
            surfaceContainerHighest=if(dark)Color(0xff283345) else Color(0xffe8ecf3),
            secondaryContainer=if(dark)Color(0xff283345) else Color(0xffe8ecf3),
            onSecondaryContainer=if(dark)Color(0xffdce9ff) else Color(0xff192438),
            primaryContainer=if(dark)Color(0xff3e5172) else Color.White,
            onPrimaryContainer=if(dark)Color.White else Color(0xff192438),
            primary=if(dark)Color(0xffb1cef9) else Color(0xff192438),
            onPrimary=if(dark)Color(0xff112951) else Color.White)
        HomeStyle.STATUS -> base.copy(surface=if(dark)Color(0xff10141c) else Color(0xfff7f9fe),
            surfaceContainer=if(dark)Color(0xff1e2530) else Color(0xffeaf0f9),
            secondaryContainer=if(dark)Color(0xff283c60) else Color(0xffd7e5ff),
            onSecondaryContainer=if(dark)Color(0xffdce9ff) else Color(0xff112750),
            primary=if(dark)Color(0xff9bbcff) else Color(0xff214eb3),
            onPrimary=if(dark)Color(0xff112951) else Color.White)
    }

/** Only Apply persists. The sample contains no real entries, package icons or live actions. */
@Composable internal fun ThemePickerDialog(appearance: Appearance, close: () -> Unit) {
    var choice by rememberSaveable { mutableStateOf(appearance.style.id) }
    val selected=HomeStyle.entries.firstOrNull{it.id==choice} ?: appearance.style
    var registered by rememberSaveable { mutableStateOf(false) }
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val title = homeText("홈 테마")+" · "+homeText("미리보기")
    val sampleScroll=rememberScrollState()
    LaunchedEffect(selected,registered){sampleScroll.scrollTo(0)}
    @Composable fun Apply() = DialogAction({appearance.choose(selected);close()}){Text(homeText("이 테마 적용"))}
    @Composable fun Cancel() = DialogCancel(close){Text(homeText("취소"))}
    @Composable fun Options(){
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val korean=LocalContext.current.resources.configuration.locales[0].language=="ko"
                val perRow=if(korean && maxWidth.value>=244*LocalDensity.current.fontScale)4 else 2
                Column(Modifier.selectableGroup(),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    HomeStyle.entries.chunked(perRow).forEach { group ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            group.forEach { item ->
                                val active=choice==item.id
                                val colors=MaterialTheme.colorScheme
                                Surface(Modifier.weight(if(perRow==4 && item==HomeStyle.STATUS)1.25f else 1f).fillMaxHeight(),
                                    color=if(active)colors.primaryContainer else colors.surface,
                                    contentColor=if(active)colors.onPrimaryContainer else colors.onSurface,
                                    border=BorderStroke(if(active)2.dp else 1.dp,if(active)colors.primary else colors.outlineVariant),
                                    shape=RoundedCornerShape(12.dp)){
                                    Box(Modifier.heightIn(min=48.dp).selectable(active,role=Role.RadioButton){choice=item.id}
                                        .padding(horizontal=2.dp,vertical=4.dp),contentAlignment=Alignment.Center){
                                        Text(homeText(item.label),textAlign=TextAlign.Center,style=MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()){
                listOf("처음 화면","등록 후").forEachIndexed{index,label->
                    SegmentedButton(selected=registered==(index==1),onClick={registered=index==1},
                        shape=SegmentedButtonDefaults.itemShape(index,2),
                        colors=SegmentedButtonDefaults.colors(activeContainerColor=MaterialTheme.colorScheme.primary,
                            activeContentColor=MaterialTheme.colorScheme.onPrimary),icon={}){
                        Text(homeText(label),textAlign=TextAlign.Center)
                    }
                }
            }
    }
    @Composable fun Preview(modifier:Modifier){
        BoxWithConstraints(modifier,contentAlignment=Alignment.TopCenter){
            val available=constraints.maxHeight
            Box(Modifier.fillMaxWidth().verticalScroll(sampleScroll),contentAlignment=Alignment.TopCenter){
                ThemeHomePreview(selected,registered,available)
            }
        }
    }
    // Short landscape displays cannot fit title, picker and two full-height
    // buttons in one vertical panel. Scroll the two columns independently.
    if(config.screenHeightDp<520 && config.screenWidthDp>=380){
        androidx.compose.ui.window.Dialog(onDismissRequest=close,
            properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.padding(12.dp).widthIn(max=800.dp).fillMaxSize(),
                shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.surface){
                Row(Modifier.padding(14.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                    Column(Modifier.weight(1.12f).verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(title,style=MaterialTheme.typography.titleMedium)
                        Options()
                        if(config.screenWidthDp<540 || LocalDensity.current.fontScale>=1.5f){
                            Apply()
                            Cancel()
                        }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Box(Modifier.weight(.7f)){Cancel()}
                            Box(Modifier.weight(1.35f)){Apply()}
                        }
                    }
                    Preview(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }else if(config.screenHeightDp<520 || (config.screenHeightDp<740 && LocalDensity.current.fontScale>=1.45f)){
        androidx.compose.ui.window.Dialog(onDismissRequest=close,
            properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.padding(10.dp).widthIn(max=520.dp).fillMaxWidth(),shape=RoundedCornerShape(24.dp),
                color=MaterialTheme.colorScheme.surface){
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(title,style=MaterialTheme.typography.titleSmall)
                        Options()
                        Preview(Modifier.fillMaxWidth().height((config.screenHeightDp*.38f).coerceIn(146f,260f).dp))
                    }
                    Apply()
                    Cancel()
                }
            }
        }
    }else PanelAlert(onDismissRequest=close,title={Text(title)},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Options()
            val height=(config.screenHeightDp*.42f).coerceIn(156f,300f)
            Preview(Modifier.fillMaxWidth().height(height.dp))
        }
    },confirmButton={Apply()},dismissButton={Cancel()})
}

@Composable private fun ThemeHomePreview(style:HomeStyle,registered:Boolean,available:Int) {
    val dark=isSystemInDarkTheme()
    val palette=homeColors(BlueDotAppearance.scheme(LocalContext.current,dark,
        if(style==HomeStyle.CLASSIC&&!registered)1f else 0f),dark,style)
    val headline=if(registered)"모두 숨겨졌어요" else "파란 점을 숨길 앱을 골라 주세요"
    val description=homeText("미리보기")+" · "+homeText(style.label)+" · "+homeText(headline)
    // Shrink the whole preview but keep the current font scale and portrait layout breakpoints.
    BoxWithConstraints(Modifier.fillMaxWidth().clearAndSetSemantics{contentDescription=description}){
        val short=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<740
        val phoneWidth=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.coerceIn(280,480)
        val limit=(maxWidth.value/phoneWidth).coerceIn(.32f,if(short).54f else if(LocalDensity.current.fontScale>=1.3f).72f else .66f)
        // Scale against the real rendered height including translated actions. Keep the
        // scroll fallback when fitting an extreme layout would make the sample illegible.
        var factor by remember(style,registered,available,limit,LocalDensity.current.fontScale){
            mutableFloatStateOf(limit)
        }
        val scale=LocalDensity.current.density*factor
        val fontScale=LocalDensity.current.fontScale
        CompositionLocalProvider(LocalDensity provides Density(scale,fontScale)){
            MaterialTheme(colorScheme=palette){
                Surface(Modifier.widthIn(max=phoneWidth.dp).fillMaxWidth().align(Alignment.Center)
                    .onSizeChanged { size ->
                        if(available>0 && size.height>available && factor>.30f)
                            factor=(factor*(available-2f)/size.height).coerceAtLeast(.30f)
                    },shape=RoundedCornerShape(24.dp),
                    border=BorderStroke(1.dp,palette.outlineVariant), color=palette.surface){
                    val cat=style==HomeStyle.CAT
                    val classic=style==HomeStyle.CLASSIC
                    val status=style==HomeStyle.STATUS
                    val stacked=classic||fontScale>=1.25f
                    val sea=style==HomeStyle.SEA
                    val light=if(sea)seaLight(if(registered)HomeScene.HIDDEN else HomeScene.EMPTY,dark,false) else null
                    val accent=light?.ink?.value ?: if(cat)Color(0xff201f25) else palette.onSurface
                    @Composable fun Actions(){
                        Column(Modifier.padding(horizontal=if(stacked && registered && (sea || cat)) BlueDotAppearance.PAGE_GUTTER.dp else 16.dp)){
                            if(stacked && registered && (sea || cat)){
                                LargeIllustratedActions({PreviewAction("앱 추가",true)},{PreviewAction("앱 복원",false)})
                            }else if(stacked||!registered){
                                PreviewAction("앱 추가",true)
                                if(registered){Spacer(Modifier.height(6.dp));PreviewAction("앱 복원",false)}
                            }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                if(!status)Box(Modifier.weight(1f)){PreviewAction("앱 복원",false)}
                                Box(Modifier.weight(1.32f)){PreviewAction("앱 추가",true)}
                                if(status)Box(Modifier.weight(1f)){PreviewAction("앱 복원",false)}
                            }
                        }
                    }
                    Column{
                        Row(Modifier.fillMaxWidth().then(if(light!=null)Modifier.seaHeader(light)
                            else Modifier.background(if(cat)catSky(dark) else palette.surface))
                            .heightIn(min=if(sea)68.dp else 0.dp).padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            if(cat||sea)IllustratedMark(accent,Modifier.size(22.dp)) else if(!classic)PeekingMark(Modifier.size(24.dp))
                            Text("bluedotOFF",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,color=accent)
                        }
                        val summary=if(registered)"등록한 2개 중 2개 숨김 확인" else null
                        if(classic){
                            Text(homeText(headline),Modifier.padding(horizontal=16.dp),style=MaterialTheme.typography.headlineMedium)
                            if(summary!=null)Text(homeText(summary),Modifier.padding(horizontal=16.dp))
                        }else HomeArtwork(style,if(registered)HomeScene.HIDDEN else HomeScene.EMPTY,headline,summary,false,light)
                        Spacer(Modifier.height(12.dp))
                        if(classic||status)Actions()
                        if(registered){
                            Surface(Modifier.padding(horizontal=16.dp,vertical=12.dp),shape=RoundedCornerShape(18.dp),color=palette.surfaceContainer){
                                Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                                        horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically,
                                            horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                            Text(homeText("등록한 앱 · 2개"),Modifier.weight(1f,fill=false),style=MaterialTheme.typography.titleMedium)
                                            val ink=palette.onSurfaceVariant
                                            if(!classic)Canvas(Modifier.size(14.dp)) {
                                                val y=if(cat).32f else .68f
                                                for(x in listOf(.08f,.92f))drawLine(ink,Offset(size.width*x,size.height*y),
                                                    Offset(center.x,size.height*(1f-y)),2.dp.toPx(),StrokeCap.Round)
                                            }
                                        }
                                        Text(homeText("편집"),style=MaterialTheme.typography.labelMedium,color=palette.primary)
                                    }
                                    if(classic || status){
                                        listOf("날씨","지도").forEach { label->
                                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                                Text(homeText(label),Modifier.weight(1f))
                                                Text(homeText("숨김 확인"),Modifier.weight(1f),color=palette.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }else if(!cat)Row(horizontalArrangement=Arrangement.spacedBy(18.dp)){
                                        listOf("날씨","지도").forEachIndexed { i,label ->
                                            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)){
                                                Box(Modifier.size(42.dp).background(if(i==0)palette.secondaryContainer else palette.tertiaryContainer,RoundedCornerShape(12.dp)),
                                                    contentAlignment=Alignment.Center){Text(homeText(label).let{it.take(it.offsetByCodePoints(0,if(it.isEmpty())0 else 1))},color=if(i==0)palette.onSecondaryContainer else palette.onTertiaryContainer)}
                                                Text(homeText(label),style=MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if(!classic&&!status)Actions()
                        Spacer(Modifier.height(12.dp))
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(vertical=10.dp),horizontalArrangement=Arrangement.SpaceAround){
                            for(label in listOf("홈","기록","설정"))Text(homeText(label),Modifier.weight(1f),textAlign=TextAlign.Center,style=MaterialTheme.typography.labelSmall,color=if(label=="홈")palette.primary else palette.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun PreviewAction(label:String, primary:Boolean){
    val colors=MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),
        color=if(primary)colors.primary else colors.surface,
        border=if(primary)null else BorderStroke(1.dp,colors.outline)){
        Box(Modifier.padding(14.dp),contentAlignment=Alignment.Center){
            Text(homeText(label),color=if(primary)colors.onPrimary else colors.primary)
        }
    }
}
