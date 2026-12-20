package app.bluedotoff

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import kotlin.math.sin
import kotlin.math.PI
import kotlin.math.cos

private fun svg(s: String): Path = PathParser().parsePathString(s).toPath()
private val fur = Color(0xff202026)
private val side = Color(0xff34343c)
private val milk = Color(0xfffff9e9)
private val ink = Color(0xff111116)
private val blush = Color(0xffffad96)

@Composable
internal fun KittenArt(scene: HomeScene, dark: Boolean, modifier: Modifier = Modifier, animate: Boolean = true) {
    val target = when (scene) { HomeScene.RETURNED -> 1f; else -> 0f }
    val awakeTarget = when (scene) { HomeScene.HIDDEN -> 0f; else -> 1f }
    val ease = Easing { t -> .5f - .5f * cos(PI.toFloat() * t) }
    val ball = animateFloatAsState(target, tween(if (animate) 507 else 0, if (animate) (if (target > 0f) 189 else 17) else 0, ease), label = "kittenBall").value
    val awake = animateFloatAsState(awakeTarget, tween(if (animate) 499 else 0, if (animate && awakeTarget == 0f) 361 else 0, ease), label = "kittenAwake").value
    val focus = animateFloatAsState(if (scene == HomeScene.CHECKING) 1f else 0f, tween(if (animate) 602 else 0, easing = ease), label = "kittenFocus").value
    Canvas(modifier) {
        val factor = minOf(size.width / 392f, size.height / 210f)
        translate((size.width - 392f * factor) / 2, (size.height - 210f * factor) / 2) {
            scale(factor, factor, Offset.Zero) {
                translate((1-ball)*18, -165f) {
                    fun shape(d: String, c: Color, stroke: Float = 0f, alpha: Float = 1f) { drawPath(svg(d), c, alpha = alpha.coerceIn(0f, 1f), style = if (stroke > 0) Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round) else androidx.compose.ui.graphics.drawscope.Fill) }
                    fun oval(x: Float,y: Float,w: Float,h: Float,c: Color) { drawOval(c, Offset(x-w,y-h), Size(w*2,h*2)) }
                    val q=awake*13
                    shape("M116 340 C79 346 43 321 50 ${288-q*.22f} C54 ${251-q} 102 ${271-q} 81 ${245-q}",fur,24f)
                    shape("M67 ${268-q*.7f} Q97 ${260-q} 81 ${245-q}",fur,23f)
                    shape("M45 ${279-q*.45f} q6 -2 13 4 M43 ${294-q*.31f} q7 -4 13 -1",side,4.4f)
                    shape("M102 354 C75 341 71 305 86 ${279-awake*5} C111 ${235-9*awake} 176 ${248-14*awake} 205 ${274-2*awake} C236 306 235 352 209 354 Z",fur)
                    shape("M100 344 Q86 330 91 311 Q93 302 102 297",side,4f)
                    shape("M112 345 Q102 320 130 310 Q147 305 161 318",ink,2f)
                    val k=((ball-.04f)/.94f).coerceIn(0f,1f)
                    if (k > .008f) {
                        val x=232+94*k; val y=328.5f-18*sin(PI.toFloat()*k)+11*(1-k)
                        clipRect(0f,170f,392f,354f) {
                            val orbScale=51f/64f
                            translate(x-50*orbScale,y-50*orbScale) {
                                scale(orbScale,orbScale,Offset.Zero) {
                                    drawCircle(brush = Brush.verticalGradient(listOf(Color(0xff619fff),Color(0xff356aff),Color(0xff1a4edc)),18f,82f), radius=32f, center=Offset(50f,50f))
                                    for ((cx,cy,w,h) in listOf(listOf(50.2f,44.4f,13.6f,20.5f),listOf(66.3f,43.9f,13.3f,20.1f))) {
                                        drawRoundRect(milk, Offset(cx-w/2,cy-h/2), Size(w,h), androidx.compose.ui.geometry.CornerRadius(w/2))
                                    }
                                    for ((cx,cy,w,h) in listOf(listOf(52.3f,42.7f,6.3f,11.4f),listOf(68.3f,42.2f,6.2f,11.2f))) {
                                        drawRoundRect(Color(0xff0a1c3c), Offset(cx-w/2,cy-h/2), Size(w,h), androidx.compose.ui.geometry.CornerRadius(w/2))
                                    }
                                }
                            }
                        }
                    }
                    shape("M121 352 C115 328 131 303 169 309 C198 310 232 297 249 322 C260 337 245 353 235 354 L121 354 Z",fur)
                    shape("M149 326 C173 306 210 314 218 326 L222 354 H144 Z",side)
                    val paw=253+32*4*ball*(1-ball)+6*ball
                    translate(paw,350f) {
                        shape("M-49 2 Q-53 -21 -26 -23 Q13 -38 29 -22 C41 -9 34 7 24 8 Q16 12 10 10 Q1 13 -11 10 Q-30 9 -49 2 Z",fur)
                        shape("M-17 -3 C-14 -22 -1 -23 10 -19 Q19 -20 24 -13 Q32 -12 33 -3 Q35 5 28 8 Q22 14 15 11 Q7 15 0 11 Q-16 12 -17 -3 Z",milk)
                        shape("M-17 -3 C-14 -22 -1 -23 10 -19 Q19 -20 24 -13 Q32 -12 33 -3 Q35 5 28 8 Q22 14 15 11 Q7 15 0 11 Q-16 12 -17 -3 Z",ink,2.4f)
                        shape("M1 10 Q-1 5 1 1 M16 11 Q13 6 16 1",ink,2.2f)
                    }
                    val hx=207+6*awake-6*focus+4*4*ball*(1-ball); val hy=308-27*awake-4*focus
                    translate(hx,hy) {
                      rotate((.012f+.09f*ball-.065f*focus)*180f/PI.toFloat(), Offset.Zero) {
                        val s=9*(1-awake)
                        shape("M-61 -7 Q-76 ${-78+s} -63 ${-76+s} Q-54 ${-78+s} -28 -51 Q-5 -58 21 -53 Q50 ${-82+s} 57 ${-78+s} Q67 ${-78+s} 61 -13 C84 32 45 43 6 43 C-47 44 -78 32 -61 -7 Z",fur)
                        shape("M-57 -29 Q-65 ${-67+s} -57 ${-63+s} Q-50 ${-59+s} -39 -46 Q-51 -40 -57 -29 M35 -47 Q53 ${-69+s} 54 ${-63+s} Q57 -47 53 -33 Q46 -42 35 -47",blush)
                        shape("M-18 -49 L-13 -35 Q-7 -36 -11 -51 M-2 -52 Q1 -32 4 -34 L6 -52 M11 -51 L13 -39 Q17 -40 20 -50",side)
                        val e=((awake-.14f)/.86f).coerceIn(0f,1f)
                        for (sign in listOf(-1,1)) {
                            val x=sign*26f+4
                            if (e > .04f) {
                                val eye=Path().apply { addOval(androidx.compose.ui.geometry.Rect(x-16f,-5f-18*e,x+16f,-5f+18*e)) }
                                clipPath(eye) {
                                    drawRect(milk, Offset(x-16,-25f), Size(32f,41f))
                                    oval(x+(1-focus)*6-sign*1.3f,-5+5*ball,8.2f,11.9f,ink)
                                    oval(x+(1-focus)*6-2,-9+5*ball,2.25f,2.25f,milk)
                                }
                            }
                            if (e < .42f) shape("M${x-11} -2 q10 11 22 0",milk,3.1f,1-e/.42f)
                            oval(sign*43f+3,13f,7.5f,3.2f,blush)
                        }
                        shape("M0 8 Q4 5 10 8 Q10 11 5 13 Q0 11 0 8 Z",blush)
                        shape("M5 13 V16 Q-1 24 -7 17 M5 16 Q11 24 17 17",milk,2.05f)
                        shape("M-55 6 L-83 1 M-55 12 L-81 16 M56 7 L83 1 M57 13 L82 20",ink,2.35f)
                        shape("M-47 6 L-64 4 M-48 12 L-65 14 M54 8 L65 6 M54 13 L65 16",milk,1.55f)
                      }
                    }
                    translate(165-5*awake,350f) {
                      rotate(-.06f*180f/PI.toFloat(), Offset.Zero) {
                        shape("M-38 -10 Q-37 -26 -19 -27 C-11 -35 20 -30 24 -20 Q35 -1 21 8 Q15 16 3 13 Q-6 17 -16 13 Q-28 15 -32 7 Q-40 5 -38 -10 Z",fur)
                        shape("M-31 1 Q-34 -15 -19 -17 Q-8 -25 1 -18 Q15 -20 19 -10 Q29 -1 22 9 Q18 15 7 13 Q-3 18 -12 13 Q-25 16 -31 1 Z",milk)
                        shape("M-31 1 Q-34 -15 -19 -17 Q-8 -25 1 -18 Q15 -20 19 -10 Q29 -1 22 9 Q18 15 7 13 Q-3 18 -12 13 Q-25 16 -31 1 Z",ink,2.4f)
                        shape("M-12 13 Q-16 8 -13 2 M7 13 Q3 7 6 2",ink,2.2f)
                      }
                    }
                    val sleepAlpha=((1-awake)*2-1).coerceIn(0f,1f)
                    translate(297f,245f) { rotate(.2f*180f/PI.toFloat(),Offset.Zero) { shape("M-10 -8 H6 L-6 9 H10",fur,4f,sleepAlpha) } }
                    translate(318f,218f) { rotate(-.1f*180f/PI.toFloat(),Offset.Zero) { shape("M-7 -6 H6 L-5 7 H7",fur,3.1f,sleepAlpha) } }
                    translate(338f,203f) { rotate(.17f*180f/PI.toFloat(),Offset.Zero) { shape("M-4 -4 H4 L-3 4 H5",fur,2.4f,sleepAlpha) } }
                    shape("M308 291 l-5 -10 M324 286 l4 -15 M340 291 l8 -7",Color(0xff292932),3.1f,((ball-.72f)/.28f).coerceIn(0f,1f))
                    for (i in 0..2) drawCircle(fur,3.7f,Offset(296f+i*14,233f-i*4),alpha=focus)
                }
            }
        }
    }
}
