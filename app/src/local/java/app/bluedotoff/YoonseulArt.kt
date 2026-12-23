package app.bluedotoff

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.asin
import kotlin.math.hypot

private fun easeSea(t: Float, a: Float, b: Float): Float {
    val u = ((t-a)/(b-a)).coerceIn(0f,1f)
    return u*u*(3f-2f*u)
}
private fun seaColor(rgb: Long) = Color(0xff000000L or rgb)

// The pinned header and the scrollable ocean use the same sky stops, timing and cut.
// Read the animation during draw. The text only recomposes on a change of contrast.
internal class SeaLight(val dark:Boolean, val night:State<Float>, val cloud:State<Float>) {
    fun color(day:Long,deep:Long,lunar:Long,mist:Long,storm:Long):Color =
        lerp(lerp(seaColor(if(dark)deep else day),seaColor(lunar),night.value),
            seaColor(if(dark)storm else mist),cloud.value)
    val top get() = color(0x94bde1,0x789ec6,0x080f23,0xaabbd3,0x1b293e)
    // Identical stop at y=68 in artwork coordinates and at the actual header bottom, at any font scale.
    val seam get() = color(0xa4d6e5,0x79b7cd,0x101f41,0xb9c7d7,0x2e3e58)
    val ink = derivedStateOf { if (seam.luminance() < .21f) Color.White else Color(0xff071c2d) }
}

@Composable internal fun seaLight(scene: HomeScene, dark: Boolean, animate: Boolean): SeaLight {
    val target = if (scene == HomeScene.RETURNED) 1f else 0f
    val night = animateFloatAsState(target, tween(if (!animate) 0 else if (target == 0f) 2460 else 1980), label = "sea night")
    val cloudy = scene == HomeScene.CHECKING || scene == HomeScene.IDLE
    val cloud = animateFloatAsState(if (cloudy) 1f else 0f, tween(if (animate) 900 else 0), label = "sea clouds")
    return remember(night,cloud,dark) { SeaLight(dark,night,cloud) }
}

internal fun Modifier.seaHeader(light:SeaLight) = drawBehind {
    drawRect(Brush.verticalGradient(listOf(light.top, light.seam)))
    val shine = light.night.value * (1f-light.cloud.value)
    val unit = size.width/392f
    // Keep every star outside the label and button strip, even in translations.
    val band=if(size.height<=69f*density)minOf((size.height-48f*density)*.36f,6f*density) else 0f
    if(shine>.001f && band>0f) {
        val ice=Color(0xffe5f4ff).copy(alpha=.7f*shine)
        fun dot(x:Float,y:Float,r:Float) = drawCircle(ice,unit*r,Offset(unit*x,y))
        dot(171f,band,1f); dot(209f,size.height-band,.7f); dot(245f,band*.7f,.8f)
        dot(269f,size.height-band*.8f,.9f); dot(339f,band,.85f); dot(56f,band,.57f)
        dot(228f,band*.8f,.52f); dot(160f,size.height-band,.48f)
    }
}

/** Decorative scene in the original 392 × 224 coordinate space. */
@Composable
internal fun YoonseulArt(scene:HomeScene, light: SeaLight, modifier: Modifier = Modifier, topCut: Float = 0f,
                         offlineArt:Boolean=false, animate:Boolean=true) {
    val surface = MaterialTheme.colorScheme.surface
    // Keep the last-known state cool and distinct from a verified clear sky.
    // Illuminate the horizon independently, leaving the header and text contrast alone.
    val haze = animateFloatAsState(if(offlineArt) 1f else 0f, tween(if(animate) 900 else 0), label="sea haze")
    Canvas(modifier) {
        val dark=light.dark
        val night=light.night.value
        val cloud=light.cloud.value
        val factor = size.width / 392f
        if (factor <= 0f || size.height <= 0f) return@Canvas
        val cut = topCut.coerceIn(0f, 223f)
        val extension = (size.height - (224f-cut)*factor).coerceAtLeast(0f)
        fun tone(day: Long, nightColor: Long, mist: Long): Color =
            lerp(lerp(seaColor(day), seaColor(nightColor), night), seaColor(mist), cloud)
        fun day(light: Long, deep: Long) = if (dark) deep else light
        val top = light.top
        if (extension > 0f) drawRect(if (cut>0f) light.seam else top, size = Size(size.width, extension + 1f))
        translate(top = extension-cut*factor) {
            scale(factor, factor, pivot = Offset.Zero) {
                clipRect(0f,cut,392f,224f) {
                    val sky = listOf(
                        0f to top,
                        68f/163f to light.seam,
                        .80f to tone(day(0xcae1df,0xb4d5d1),0x243969,day(0xc6cfd8,0x43516a)),
                        1f to tone(day(0xf8d5b0,0xf5cda8),0x3c5285,day(0xd3d5d7,0x58647c))
                    )
                    drawRect(Brush.verticalGradient(*sky.toTypedArray(), startY=0f,endY=163f), size=Size(392f,163f))
                    val progress = 1f-night
                    val k = easeSea(progress,.07f,.72f)
                    val mx = 322f+15f*k+3f*sin(k*PI.toFloat())
                    val my = 100.4f+91.6f*k
                    val radius = 24.1f
                    fun visible(dx: Float, dy: Float): Float {
                        val u=(hypot(dx,dy)/(2f*radius)).coerceIn(0f,1f)
                        return 2f*(asin(u)+u*sqrt((1f-u*u).coerceAtLeast(0f)))/PI.toFloat()
                    }
                    val rim=visible(3.4f,2.4f)
                    val flux=((visible(mx-318.6f,my-98f)-rim)/(1f-rim)).coerceIn(0f,1f)
                    val mistLight=cloud*haze.value*progress
                    val clear=1f-cloud+(if(dark) .66f else .48f)*mistLight
                    val shine=progress*clear
                    val warmth=(clear+.12f*mistLight)*flux
                    val dawn=warmth*night
                    fun light(cx: Float, cy: Float, rx: Float, ry: Float, alpha: Float, vararg stops: Pair<Float,Color>) {
                        if (alpha <= .001f) return
                        translate(cx,cy) {
                            scale(rx,ry,pivot=Offset.Zero) {
                                drawRect(Brush.radialGradient(*stops, center=Offset.Zero, radius=1f),
                                    Offset(-1f,-1f),Size(2f,2f),alpha=alpha.coerceIn(0f,1f))
                            }
                        }
                    }
                    fun strokeGlint(x:Float,y:Float,w:Float,h:Float,c:Color,a:Float) {
                        if (a <= .001f) return
                        val p=Path().apply { moveTo(x-w,y); quadraticTo(x,y-h,x+w,y); quadraticTo(x,y+h,x-w,y); close() }
                        drawPath(p,c.copy(alpha=(c.alpha*a).coerceIn(0f,1f)))
                    }
                    fun patch(c:Color,a:Float,block:Path.()->Unit) {
                        if(a>.001f) drawPath(Path().apply(block),c.copy(alpha=(c.alpha*a).coerceIn(0f,1f)))
                    }
                    fun star(x:Float,y:Float,s:Float,c:Color,a:Float) {
                        patch(c,a) {
                            moveTo(x,y-s*1.55f); quadraticTo(x+s*.09f,y-s*.1f,x+s,y)
                            quadraticTo(x+s*.09f,y+s*.1f,x,y+s*1.55f)
                            quadraticTo(x-s*.09f,y+s*.1f,x-s,y)
                            quadraticTo(x-s*.09f,y-s*.1f,x,y-s*1.55f); close()
                        }
                    }
                    clipRect(0f,0f,392f,162f) {
                        val cast=.98f*(.39f*dawn+.82f*shine)
                        // Keep the warmest part of the mist to the right of the last-known count.
                        light(322f,134f,148f-55f*mistLight,66f,cast,0f to seaColor(0xffbc83),.32f to Color(0xc4ffb07f),.76f to Color(0x2dffae93),1f to Color(0x00ff957f))
                        light(305f+16f*mistLight,161f,218f-126f*mistLight,25f,cast,0f to seaColor(0xffcf93),.62f to Color(0x75feb482),1f to Color(0x00ffc6a4))
                        val fog=if(dark) seaColor(0xffe6c4) else seaColor(0xffefd9)
                        translate(12f*(1f-shine),0f) {
                            patch(fog,.39f*shine+.09f*cloud) {
                                moveTo(396f,84f); cubicTo(377f,83f,381f,91f,354f,90f)
                                cubicTo(342f,90f,334f,97f,309f,95f); cubicTo(329f,99f,370f,98f,396f,95f); close()
                            }
                            patch(fog,.58f*shine+.09f*cloud) {
                                moveTo(396f,126f); cubicTo(366f,127f,361f,133f,345f,131f)
                                cubicTo(328f,132f,326f,135f,291f,136f); quadraticTo(333f,138f,396f,135f); close()
                            }
                            patch(seaColor(0xdfebe5),.19f*shine) {
                                moveTo(178f,49f); cubicTo(189f,48f,193f,44f,207f,45f)
                                cubicTo(215f,46f,217f,41f,253f,42f); cubicTo(225f,44f,218f,51f,178f,49f); close()
                            }
                            strokeGlint(237f,47f,31f,1.55f,seaColor(0xe6eee2),.28f*shine)
                            strokeGlint(204f,53f,19f,1f,seaColor(0xe9f2ec),.25f*shine)
                            strokeGlint(301f,140f,33f,1.9f,fog,.58f*shine)
                            strokeGlint(357f,143f,32f,1.05f,fog,.72f*shine)
                        }
                        patch(seaColor(0x658ea4),.5f*shine) {
                            moveTo(-2f,151f); cubicTo(22f,146f,33f,154f,51f,154f)
                            cubicTo(64f,154f,70f,149f,85f,151f); cubicTo(105f,154f,113f,159f,131f,158f)
                            cubicTo(164f,158f,175f,150f,196f,151f); cubicTo(208f,150f,208f,153f,222f,154f)
                            cubicTo(237f,156f,241f,160f,274f,162.5f); lineTo(322f,163f)
                            cubicTo(354f,160f,363f,146f,396f,144f); lineTo(396f,163f); lineTo(-2f,163f); close()
                        }
                        patch(seaColor(0x417a99),.58f*shine) {
                            moveTo(-2f,147f); cubicTo(12f,146f,18f,152f,34f,152f)
                            cubicTo(57f,151f,58f,157f,80f,157f); cubicTo(111f,157f,111f,161f,155f,162.3f)
                            lineTo(328f,163f); cubicTo(361f,161f,368f,156f,381f,154f); lineTo(397f,152f)
                            lineTo(397f,163f); lineTo(-2f,163f); close()
                        }
                        val stars=listOf(Triple(171f,26f,1f),Triple(209f,43f,.7f),Triple(245f,22f,.8f),Triple(269f,64f,.9f),Triple(290f,32f,.6f),Triple(339f,30f,.85f),Triple(376f,77f,.75f),Triple(16f,77f,.65f),Triple(104f,78f,.7f),Triple(135f,12f,.65f),Triple(358f,134f,.9f),Triple(257f,129f,.7f),Triple(272f,108f,.64f),Triple(382f,119f,.61f),Triple(198f,71f,.75f),Triple(56f,29f,.57f),Triple(228f,15f,.52f),Triple(369f,151f,.57f),Triple(243f,56f,.58f),Triple(160f,58f,.48f))
                        if(night>.001f) for((x,y,s) in stars) drawCircle(seaColor(0xe5f4ff).copy(alpha=night*(.2f+.47f*s)),s,Offset(x,y))
                        star(236f,36f,2.1f,seaColor(0xe7f0ff),.93f*night)
                        star(278f,84f,1.65f,seaColor(0xb8d4ff),.78f*night)
                        star(362f,106f,1.8f,seaColor(0xe6f4ff),night)
                        if(clear>.001f) {
                            light(318.6f,105f,48f,46f,clear*(.10f+.18f*flux),0f to seaColor(0xffd285),.48f to Color(0x7effbd74),1f to Color(0x00f78d6f))
                            val sun=listOf(seaColor(day(0xffe4aa,0xffe4aa)),seaColor(day(0xffc584,0xffc584)),seaColor(day(0xf9a575,0xf9a575)))
                            drawCircle(Brush.verticalGradient(sun,73.9f,122.1f),24.44f,Offset(318.6f,98f),alpha=clear)
                            translate(7.2f*(1f-shine),0f) {
                                patch(fog,.63f*shine) {
                                    moveTo(282f,114f); cubicTo(308f,115f,324f,110f,335f,110f)
                                    cubicTo(357f,110f,358f,103f,394f,104f); lineTo(394f,112f)
                                    cubicTo(364f,111f,326f,118f,282f,114f); close()
                                }
                                strokeGlint(331f,117.8f,33f,1.95f,fog,.79f*shine)
                                strokeGlint(307f,121.7f,21f,1.35f,fog,.7f*shine)
                                strokeGlint(368f,115.7f,15f,1.4f,fog,.57f*shine)
                            }
                        }
                        if(night>0f && my<188f) {
                            drawCircle(Brush.verticalGradient(listOf(seaColor(0x619fff),seaColor(0x356aff),seaColor(0x1a4edc)),my-radius,my+radius),radius,Offset(mx,my),alpha=clear)
                            val look=((progress-.04f)/.36f).coerceIn(0f,1f)
                            val f=48.2f/64f
                            if(clear>0f) {
                                for((x,y,w) in listOf(Triple(50.2f,44.4f,13.6f),Triple(66.3f,43.9f,13.3f))) {
                                    drawRoundRect(seaColor(0xfffdf4).copy(alpha=clear),Offset(mx+(x-50f)*f-w*f/2,my+(y-50f)*f-10.2f*f),Size(w*f,20.5f*f),cornerRadius=androidx.compose.ui.geometry.CornerRadius(w*f/2))
                                }
                                for((x,y,w) in listOf(Triple(52.3f,42.7f,6.3f),Triple(68.3f,42.2f,6.2f))) {
                                    drawRoundRect(seaColor(0x0a1c3c).copy(alpha=clear),Offset(mx+(x-3f*look-50f)*f-w*f/2,my+(y+3.2f*look-50f)*f-5.7f*f),Size(w*f,11.4f*f),cornerRadius=androidx.compose.ui.geometry.CornerRadius(w*f/2))
                                }
                            }
                        }
                        if(cloud>0f && night<.27f && scene==HomeScene.CHECKING) {
                            val c=(if(dark) seaColor(0xe5ebf5) else seaColor(0x102039)).copy(alpha=cloud*(1f-night/.27f))
                            drawCircle(c,12.75f,Offset(318f,118f),style=Stroke(2.1f))
                            drawLine(c,Offset(318f,110.5f),Offset(318f,118.3f),2.1f,cap=StrokeCap.Round)
                            drawLine(c,Offset(318f,118.3f),Offset(323.3f,121.4f),2.1f,cap=StrokeCap.Round)
                        }
                    }
                    val tide=easeSea(progress,.275f,.85f)
                    val front=326f-396f*tide
                    fun waterTone(light:Long,deep:Long):Color = if(dark) lerp(seaColor(light),seaColor(0x1f567b),.16f) else seaColor(deep)
                    fun seaBrush(a:Color,b:Color,c:Color,y:Float): Brush {
                        val stops=Array(17) { j ->
                            val x=j*392f/16
                            val wet=easeSea(x-front+(y-175f)*.6f,-62f,72f)
                            val s=.22f*progress+.78f*wet*easeSea(progress,.245f,.55f)
                            (j/16f) to lerp(lerp(b,a,s),c,cloud)
                        }
                        return Brush.horizontalGradient(*stops,startX=0f,endX=392f)
                    }
                    val mistSea=if(dark) seaColor(0x4c607e) else seaColor(0x9caec2)
                    drawRect(seaBrush(waterTone(0x80d5cb,0x89dbd4),seaColor(0x395483),mistSea,163f),Offset(0f,162f),Size(392f,62f))
                    drawRect(seaBrush(seaColor(0xffdda4),seaColor(0x657fac),if(dark) seaColor(0x7c8ba0) else seaColor(0xc3cfda),162f),Offset(0f,161.6f),Size(392f,.95f))
                    light(318f,165f,96f,19f,.66f*warmth,0f to seaColor(0xffd384),.33f to Color(0x7df9bb72),1f to Color(0x00ffb567))
                    val lightInk=tone(0xd0f1e2,0xadcaff,if(dark) 0x9fb6d4 else 0xd0deea)
                    fun glitter(points:List<FloatArray>,c:Color,amount:Float) {
                        if(amount<=.001f) return
                        for(p in points) strokeGlint(p[0],p[1],p[2],if(p.size>4)p[4] else 1f,c,amount*p[3])
                    }
                    val lightPoints=listOf(floatArrayOf(35f,165f,29f,.53f),floatArrayOf(85f,164f,18f,.45f),floatArrayOf(154f,168f,37f,.43f),floatArrayOf(103f,172f,24f,.36f),floatArrayOf(203f,164.3f,12f,.51f),floatArrayOf(367f,166f,34f,.68f),floatArrayOf(245f,166f,18f,.42f),floatArrayOf(213f,170f,15f,.56f),floatArrayOf(265f,164f,22f,.52f),floatArrayOf(186f,166f,8f,.63f),floatArrayOf(11f,168f,13f,.63f),floatArrayOf(351f,164f,25f,.41f))
                    glitter(lightPoints,lightInk,.96f-.6f*night)
                    val glint=1f-easeSea(progress,.23f,.64f)
                    val amber=if(dark) seaColor(0xffebaf) else seaColor(0xffe5ab)
                    val beam=lerp(lerp(amber,lerp(seaColor(0x90baff),amber,easeSea(flux,.07f,.68f)),night),seaColor(0xbcc9d8),cloud-.74f*mistLight)
                    val flare=(glint*.8f+warmth*.98f).coerceIn(0f,1f)
                    glitter(listOf(floatArrayOf(318f,163.6f,29f,.96f,1.4f),floatArrayOf(314f,165.6f,17f,.9f,1.1f),floatArrayOf(326f,167f,16f,.97f,1.65f),floatArrayOf(306f,168.8f,11f,.9f,1.5f),floatArrayOf(325f,169.2f,8f,.84f),floatArrayOf(296f,166.2f,5f,.86f),floatArrayOf(344f,165f,5f,.79f)),beam,flare)
                    fun wave(y:Float,c:Brush,curve:Path.()->Unit) {
                        drawPath(Path().apply { moveTo(-3f,y); curve(); lineTo(396f,224f); lineTo(-3f,224f); close() },c)
                    }
                    wave(171f,seaBrush(waterTone(0x4ec3c0,0x5ccaca),seaColor(0x2f4b7e),if(dark) seaColor(0x40587a) else seaColor(0x94afc6),171f)) {
                        cubicTo(66f,158f,95f,191f,167f,176f); cubicTo(241f,159f,260f,179f,325f,173f); cubicTo(351f,171f,372f,168f,395f,169f)
                    }
                    glitter(listOf(floatArrayOf(299f,175f,12f,.78f),floatArrayOf(317f,176.8f,17f,.89f,1.6f),floatArrayOf(332f,174.4f,7f,.82f),floatArrayOf(304f,179f,8f,.75f,1.4f),floatArrayOf(327f,180f,14f,.73f,1.8f),floatArrayOf(286f,177.7f,5f,.89f),floatArrayOf(341f,178f,6f,.8f),floatArrayOf(316f,183f,17f,.73f,1.42f)),beam,flare)
                    val water=175.4f+.56f*sin(progress*9f)
                    if(night>0f || scene==HomeScene.EMPTY) {
                        translate(top=water-175.4f) { drawWhale(progress) }
                        val swell=sin(PI.toFloat()*easeSea(progress,.22f,.98f))
                        val point=288f+39f*easeSea(progress,.08f,.73f)
                        strokeGlint(point,water,76f-38f*easeSea(progress,.25f,.67f),1.1f,seaColor(0xd7eeff),.76f*(1f-easeSea(progress,.68f,.98f)))
                        strokeGlint(point-38f-17f*swell,water+3f,13f+14f*swell,.92f,seaColor(0xd7eeff),.56f*(1f-easeSea(progress,.65f,.96f)))
                        strokeGlint(point+26f,water+3.2f,18f,1.25f,seaColor(0xd7eeff),.6f*(1f-easeSea(progress,.36f,.89f)))
                        strokeGlint(point-1f,water+6f,11f+13f*swell,.92f,seaColor(0xd7eeff),.47f*(1f-easeSea(progress,.68f,.96f)))
                        for(v in listOf(floatArrayOf(.34f,339f,11f,1.25f,8f),floatArrayOf(.365f,347f,16f,1.5f,10f),floatArrayOf(.382f,349f,25f,.95f,6f),floatArrayOf(.49f,283f,-19f,1.12f,10f),floatArrayOf(.507f,288f,-9f,1.6f,12f),floatArrayOf(.53f,298f,-13f,.86f,6f),floatArrayOf(.625f,315f,8f,1.23f,8f),floatArrayOf(.65f,308f,-12f,1.1f,6f))) {
                            val t=(progress-v[0])/.16f
                            if(t>0f && t<1f) drawOval(seaColor(0xecf7ff).copy(alpha=(minOf(1f,t*7f,(1f-t)*5f)*.92f).coerceIn(0f,1f)),Offset(v[1]+t*v[2]-v[3]*.84f,water-4f*v[4]*t*(1f-t)-v[3]*1.14f),Size(v[3]*1.68f,v[3]*2.28f))
                        }
                    }
                    val lean=night*2.6f
                    val face=easeSea(progress,.3f,.62f)*clear
                    patch(seaColor(0xb9f3db),face*.56f) {
                        moveTo(-1f,181f); cubicTo(70f,164f,101f,205f,192f,184f)
                        cubicTo(210f,179f,241f,179f,266f,182f); cubicTo(233f,179f,221f,181f,192f,186f)
                        cubicTo(98f,209f,65f,167f,-1f,181f); close()
                    }
                    wave(181f,seaBrush(waterTone(0x20a3b5,0x2aa7bc),seaColor(0x233c67),if(dark) seaColor(0x344a67) else seaColor(0x7397b5),181f)) {
                        cubicTo(67f,164f+lean,100f,206f,192f,184f); cubicTo(266f,166f-lean,304f,206f,395f,174f+lean)
                    }
                    glitter(listOf(floatArrayOf(303f,191f,17f,.75f,1.5f),floatArrayOf(323f,193f,10f,.82f,1.5f),floatArrayOf(307f,195.5f,5f,.63f,1.5f),floatArrayOf(340f,190.4f,4f,.81f),floatArrayOf(291f,193.3f,4f,.61f)),beam,flare*.81f)
                    glitter(listOf(floatArrayOf(35f,184f,18f,.57f),floatArrayOf(62f,185f,9f,.7f),floatArrayOf(218f,186f,22f,.63f),floatArrayOf(147f,195f,18f,.46f),floatArrayOf(202f,189f,15f,.61f),floatArrayOf(239f,184.5f,9f,.8f),floatArrayOf(356f,189f,12f,.43f)),lightInk,shine)
                    wave(186f,seaBrush(waterTone(0x147a9f,0x2789ad),seaColor(0x1b3054),if(dark) seaColor(0x243851) else seaColor(0x5f809f),186f)) {
                        cubicTo(76f,215f,109f,178f-lean,180f,191f); cubicTo(250f,204f+lean,273f,215f,344f,196f); cubicTo(373f,189f,385f,188f,396f,189f)
                    }
                    glitter(listOf(floatArrayOf(312f,190f,18f,.69f,1.2f),floatArrayOf(324f,192f,25f,.62f,1.2f),floatArrayOf(312f,195.5f,8f,.56f,1.1f),floatArrayOf(298f,197f,13f,.55f,1.3f),floatArrayOf(330f,197.5f,5f,.5f)),beam,.64f*dawn+.51f*shine)
                    patch(seaColor(0xb9f3db),face*.42f) {
                        moveTo(157f,190f); cubicTo(211f,188f,250f,218f,307f,205.6f)
                        cubicTo(261f,221f,227f,199f,190f,194f); quadraticTo(172f,190.5f,157f,190f); close()
                    }
                    wave(198f,seaBrush(waterTone(0x17496d,0x9dd0db),seaColor(0x122341),seaColor(0x364f6b),198f)) {
                        cubicTo(67f,182f+lean,119f,227f,200f,207f); cubicTo(284f,186f-lean,325f,220f,395f,202f)
                    }
                    for(p in listOf(floatArrayOf(59f,176f,1.35f),floatArrayOf(117f,181f,.88f),floatArrayOf(193f,170f,1.4f),floatArrayOf(219f,181f,.85f),floatArrayOf(248f,173f,1.6f),floatArrayOf(348f,184f,1.3f),floatArrayOf(275f,191f,1.35f),floatArrayOf(324f,172f,1.8f))) {
                        val dx=p[0]-front-42f
                        val flash=exp(-(dx*dx)/1140f)
                        star(p[0],p[1],p[2]*(1f+flash*.7f),seaColor(0xffe8ae),face*(flash+.62f*shine))
                    }
                    for((j,p) in listOf(Triple(269f,109f,.86f),Triple(281f,94f,.61f),Triple(282f,122f,.52f)).withIndex()) {
                        val v=easeSea(progress,.54f+j*.052f,.945f+j*.025f)
                        if(v<=0f || clear<=0f) continue
                        val flight=1f-(1f-v).let { it*it*sqrt(it) }
                        val tx=306f+j*4f+(p.first-306f-j*4f)*flight
                        val ty=171f+(p.second-171f)*flight-sin(v*PI.toFloat())*5f
                        val s=p.third*(.38f+.62f*flight)
                        val flap=(1f-v)*sin(4.3f*PI.toFloat()*v)*4.2f
                        translate(tx,ty) {
                            rotate((-.14f+.2f*j)*180f/PI.toFloat(),pivot=Offset.Zero) {
                                scale(s,s,pivot=Offset.Zero) {
                                    val wings=Path().apply {
                                        moveTo(-9f,-2.9f+flap); quadraticTo(-2f,-3.2f+.42f*flap,0f,1.3f)
                                        quadraticTo(2f,-3.9f+.42f*flap,8.2f,-4f+flap)
                                    }
                                    val gull=lerp(seaColor(0x274d69),seaColor(0xffe4c3),if(dark)mistLight else 0f)
                                    drawPath(wings,gull.copy(alpha=easeSea(v,0f,.32f)*clear*.89f),style=Stroke(1.95f,cap=StrokeCap.Round))
                                }
                            }
                        }
                    }
                    seaEdge(surface)
                }
            }
        }
    }
}

// The tail, body and flipper pivot separately as the whale dives behind the wave.
private fun DrawScope.drawWhale(t: Float) {
    fun step(lo: Float, hi: Float): Float {
        val u = ((t-lo)/(hi-lo)).coerceIn(0f,1f)
        return u*u*(3f-2f*u)
    }
    val pi = Math.PI.toFloat()
    val lift = sin(pi*step(.005f,.39f))
    val pitch = -.14f*lift+.86f*step(.205f,.575f)
    val neck = .075f*sin(pi*step(0f,.25f))+.95f*step(.31f,.68f)
    val twist = -.16f*sin(pi*step(0f,.3f))+.55f*step(.32f,.55f)-.52f*step(.57f,.77f)
    val body = Offset(308f+42f*step(0f,.84f),155.5f-3.4f*lift+107f*step(.25f,.905f))
    fun turn(p: Offset, a: Float, b: Float, angle: Float) =
        p + Offset(a*cos(angle)-b*sin(angle), b*cos(angle)+a*sin(angle))
    fun shoulder(a: Float, b: Float) = turn(body,a-83f,b-25f,pitch)
    val hip = shoulder(58f,28f)
    fun lower(a: Float, b: Float) = turn(hip,a-58f,b-28f,neck)
    val joint = lower(15f,16f)
    fun fluke(a: Float, b: Float) = turn(joint,a-15f,b-16f,twist)
    val finbase = shoulder(71f,37f)
    fun fin(a: Float, b: Float) = turn(finbase,a-71f,b-37f,pitch-.36f*step(.08f,.34f)+.4f*step(.32f,.65f))
    fun Path.curve(a: Offset, b: Offset, c: Offset) = cubicTo(a.x,a.y,b.x,b.y,c.x,c.y)
    fun Path.start(point: Offset) = moveTo(point.x, point.y)
    fun Path.line(point: Offset) = lineTo(point.x, point.y)
    val shape = Path().apply {
        start(fluke(0f,0f))
        curve(fluke(4f,4.9f),fluke(11.8f,2.9f),fluke(15.4f,9.1f))
        curve(fluke(18.4f,2.7f),fluke(26f,5.4f),fluke(30.6f,0.4f))
        curve(fluke(30.3f,10.4f),fluke(21.3f,12.9f),fluke(18.3f,15.4f))
        curve(lower(14.7f,18.3f),lower(21.4f,27.9f),lower(32.2f,27.9f))
        curve(lower(47.3f,27.9f),shoulder(67.8f,2.1f),shoulder(94f,2.1f))
        curve(shoulder(108f,2.1f),shoulder(119.8f,9.9f),shoulder(120f,21.7f))
        curve(shoulder(120.2f,33.2f),shoulder(104.4f,45.4f),shoulder(87.5f,48f))
        curve(shoulder(76.5f,49.9f),lower(50.1f,50f),lower(38f,46.95f))
        curve(lower(22f,43f),lower(13f,33.8f),lower(13.2f,19.3f))
        curve(fluke(13f,14.4f),fluke(0.9f,14.6f),fluke(0f,0f))
        close()
    }
    clipRect(0f,0f,392f,175.4f) {
        drawPath(shape, Brush.verticalGradient(listOf(Color.White, Color(0xffedf3ff), Color(0xffd9e6fb)), body.y-26f, body.y+24f))
        clipPath(shape) {
            drawPath(Path().apply {
                start(lower(25f,48f))
                curve(lower(44f,46f),shoulder(84f,29f),shoulder(121f,21f))
                line(shoulder(127f,60f))
                line(lower(26f,63f))
                close()
            }, Color(0xffa4b9db))
        }
        drawCircle(Color(0xff182843), 1.8f, shoulder(99.2f,18.8f))
    }
    clipRect(0f,0f,392f,178.5f) {
        drawPath(Path().apply {
            start(fin(79f,31f))
            curve(fin(74.7f,41.8f),fin(65.1f,47.9f),fin(53.2f,47.8f))
            curve(fin(59.6f,43.7f),fin(61.9f,36.3f),fin(62.1f,32f))
            close()
        }, Color(0xffe9f1ff))
    }
}

// Both illustrations end on this same wave, in the sea's 392 by 224 coordinate system.
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.seaEdge(surface:Color) {
    drawPath(Path().apply {
        moveTo(-3f,213f); cubicTo(73f,198f,107f,230f,199f,215f)
        cubicTo(285f,201f,318f,207f,395f,214f)
        lineTo(396f,225f); lineTo(-3f,225f); close()
    },surface)
}
