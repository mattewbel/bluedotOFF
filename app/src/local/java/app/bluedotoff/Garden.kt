package app.bluedotoff

import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal fun yardInk(dark:Boolean) = if(dark)Color(0xfffff8e6) else Color(0xff232e26)

@Composable internal fun yardLayer(previous:Boolean,header:Boolean,returned:Boolean=false):Modifier {
    val dark = isSystemInDarkTheme()
    val sky = if(dark) {
        if(previous)Color(0xff2a2848) else Color(0xff162f41)
    } else if(previous)Color(0xfff8e6c4) else Color(0xffd6e8e0)
    if(header) return Modifier.drawBehind { drawRect(sky) }
    val festive=LocalFestive.current
    val art=ImageBitmap.imageResource(when {
        festive && returned -> R.drawable.yard_xmas_returned
        returned -> R.drawable.yard_base_returned
        festive && previous -> R.drawable.yard_xmas_previous
        festive -> R.drawable.yard_xmas_current
        previous -> R.drawable.yard_base_previous
        else -> R.drawable.yard_base_current
    })
    return Modifier.clipToBounds().drawBehind {
        val tall=(size.width*295/390).roundToInt()
        drawRect(sky)
        drawImage(art,dstOffset=IntOffset(0,size.height.roundToInt()-tall),
            dstSize=IntSize(size.width.roundToInt(),tall),filterQuality=FilterQuality.High)
    }
}

@Composable internal fun Decoration(id:Int,modifier:Modifier,alignment:Alignment=Alignment.Center) {
    Image(painterResource(id),null,modifier,alignment=alignment,contentScale=ContentScale.Fit)
}

@Composable internal fun HeaderLights(style:HomeStyle) {
    if(LocalDensity.current.fontScale>=1.20f || style==HomeStyle.SEA || style==HomeStyle.STATUS)return
    BoxWithConstraints(Modifier.fillMaxWidth()){
        if(maxWidth>=304.dp*LocalDensity.current.fontScale.coerceAtLeast(1f)){
            val width=if(style==HomeStyle.CLASSIC)80.dp else 96.dp
            Decoration(R.drawable.winter_edge,Modifier.align(Alignment.TopEnd).padding(end=55.dp).width(width))
        }
    }
}

// Leave the headline and summary their full width. Omit the tree if either needs that space.
@Composable internal fun ClassicHeadline(label:String,summary:String?,roomForTree:Boolean,total:Int=0) {
    val scale=LocalDensity.current.fontScale
    val style=(if(scale>=1.5f)MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium).copy(lineBreak=LineBreak.Heading)
    if(scale>=1.27f) {
        HomeLine(total,true,style,balance=true) {
            ArtworkText(label,MaterialTheme.colorScheme.onSurface,androidx.compose.ui.text.style.TextAlign.Start,style)
        }
        return
    }
    val title=homeText(label)
    val tree = if(LocalFestive.current && roomForTree) {
        val art=ImageBitmap.imageResource(R.drawable.winter_classic)
        val measure=rememberTextMeasurer()
        val caption=summary?.let { homeText(it) }.orEmpty()
        val used=maxOf(measure.measure(title,style,softWrap=false).size.width,
            measure.measure(caption,MaterialTheme.typography.bodyLarge,softWrap=false).size.width)
        Modifier.drawBehind {
            val dim=minOf(size.width-used-8.dp.toPx(),85.dp.toPx()).roundToInt()
            if(dim>=41.dp.toPx()){
                val h=(dim*88/90f).roundToInt()
                val y=(size.height/2+15.dp.toPx()-h/2).roundToInt()
                drawImage(art,dstOffset=IntOffset(size.width.toInt()-dim,y),
                    dstSize=IntSize(dim,h),filterQuality=FilterQuality.High)
            }
        }
    } else Modifier
    HomeLine(total,true,style,balance=false) {
        Text(title,Modifier.fillMaxWidth().then(tree),style=style)
    }
}

internal fun yardColors(cs:ColorScheme,dark:Boolean): ColorScheme = cs.copy(
    surface=if(dark)Color(0xff182421) else Color(0xfffaf6ec),
    surfaceContainer=if(dark)Color(0xff263833) else Color(0xfff6f1e4),
    surfaceContainerHighest=if(dark)Color(0xff34493f) else Color(0xffe5edde),
    onSurface=if(dark) Color(0xfff6f1de) else Color(0xff292d27),
    onSurfaceVariant=if(dark) Color(0xffd3dacf) else Color(0xff51574e),
    outlineVariant=if(dark) Color(0xff53665b) else Color(0xffd2c9b5),
    primary=if(dark) Color(0xffabd6bd) else Color(0xff285749),
    onPrimary=if(dark)Color(0xff112e25) else Color.White,
    secondaryContainer=if(dark) Color(0xff364d43) else Color(0xffe1ead8),
    onSecondaryContainer=if(dark)Color(0xffdaf0df) else Color(0xff1f483b),
    primaryContainer=if(dark)Color(0xff284a40) else Color(0xffdfebdc),
    onPrimaryContainer=if(dark)Color(0xffdef4e7) else Color(0xff18382e))
