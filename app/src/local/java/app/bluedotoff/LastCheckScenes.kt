package app.bluedotoff

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.PI

private fun lc(rgb: Long) = Color(0xff000000L or rgb)
private fun DrawScope.lshape(d: String, c: Color, line: Float = 0f) {
    drawPath(PathParser().parsePathString(d).toPath(), c,
        style = if (line > 0f) Stroke(line, cap = StrokeCap.Round) else androidx.compose.ui.graphics.drawscope.Fill)
}
private fun DrawScope.lell(x: Float, y: Float, rx: Float, ry: Float, c: Color) {
    drawOval(c, Offset(x-rx,y-ry), Size(rx*2,ry*2))
}
private fun DrawScope.lshade(d: String, top: Color, bottom: Color, y: Float, end: Float) {
    drawPath(PathParser().parsePathString(d).toPath(),
        Brush.verticalGradient(listOf(top,bottom),y,end))
}
private fun DrawScope.lclock(x: Float, y: Float, r: Float, rim: Color) {
    drawCircle(rim,r,Offset(x,y))
    drawCircle(lc(0x171c25),r*.87f,Offset(x,y))
    drawCircle(lc(0xf5efe2),r*.77f,Offset(x,y))
    for (i in 0 until 12) {
        val a = i*PI/6
        val dx=sin(a).toFloat(); val dy=-cos(a).toFloat()
        drawLine(lc(0x514b44),Offset(x+dx*r*.62f,y+dy*r*.62f),
            Offset(x+dx*r*.71f,y+dy*r*.71f),r*.045f,StrokeCap.Round)
    }
    drawLine(lc(0x33302d),Offset(x,y),Offset(x+r*.27f,y-r*.42f),r*.08f,StrokeCap.Round)
    drawLine(lc(0x33302d),Offset(x,y),Offset(x+r*.4f,y+r*.17f),r*.08f,StrokeCap.Round)
    drawCircle(lc(0x33302d),r*.075f,Offset(x,y))
}
private fun DrawScope.lfit(w: Float, h: Float, body: DrawScope.() -> Unit) {
    val f=minOf(size.width/w,size.height/h)
    if (f <= 0f) return
    translate((size.width-w*f)/2,(size.height-h*f)/2) {
        scale(f,f,Offset.Zero) { body() }
    }
}

/** Transparent cat and alarm clock, in a 300 by 165 coordinate space. */
@Composable internal fun LastCheckCat(modifier: Modifier) {
    Canvas(modifier) {
        lfit(300f,165f) {
            val fur=lc(0x202026); val edge=lc(0x15151a); val light=lc(0xf5eddf)
            lshape("M65 151 C23 151 8 116 20 87 C26 66 56 57 40 46 C23 32 43 12 58 27 C84 52 48 70 42 98 C36 120 48 137 70 137 Z",fur)
            lshape("M23 91 Q30 87 37 93 M20 104 Q27 100 34 105",lc(0x34343b),4f)
            lshade("M58 157 C35 140 42 104 65 83 Q92 60 124 73 L202 96 Q223 129 201 157 Z",
                lc(0x29292f),fur,70f,157f)
            lshape("M67 151 Q56 137 66 122",edge,2f)
            lshape("M193 89 C191 66 210 53 227 60 Q240 65 235 82 Q222 94 193 89 Z",edge)
            lshape("M198 83 C197 65 213 58 225 64 Q236 68 231 81 Q222 89 198 83 Z",light)
            lshape("M211 82 Q212 90 218 88 M224 81 Q223 87 219 89",edge,2f)
            lshape("M85 108 Q72 91 75 60 Q76 41 87 43 Q103 46 126 63 Q140 58 155 58 Q172 24 186 21 Q198 19 204 72 Q219 89 212 113 Q200 142 167 151 Q121 159 92 140 Z",edge)
            lshade("M85 104 Q76 82 79 60 Q80 45 88 47 Q104 51 126 68 Q141 62 158 63 Q173 29 186 25 Q194 24 200 75 Q214 89 208 111 Q196 138 164 146 Q122 154 95 137 Z",
                lc(0x29292f),fur,49f,148f)
            lshape("M85 56 Q94 55 112 73 Q101 78 95 89 Q87 76 85 56 Z",lc(0xffad96))
            lshape("M171 60 Q178 40 186 35 Q192 42 192 65 Z",lc(0xffad96))
            lshape("M127 67 Q137 73 140 82 M139 64 Q147 69 150 79",lc(0x36363c),3f)
            drawOval(Brush.verticalGradient(listOf(lc(0xfff9ed),lc(0xe4dacc)),91f,126f),
                Offset(123f,91f),Size(32f,34f))
            drawOval(Brush.verticalGradient(listOf(lc(0xfff9ed),lc(0xe4dacc)),78f,114f),
                Offset(168f,78f),Size(28f,36f))
            lell(146f,108f,7.5f,11f,edge); lell(187f,96f,7f,11f,edge)
            drawCircle(Color.White,2f,Offset(148f,104f)); drawCircle(Color.White,2f,Offset(189f,92f))
            lell(164f,114f,4.5f,2.8f,lc(0xffaa97))
            lshape("M164 117 Q161 126 154 122 M164 117 Q168 125 172 119",light,1.8f)
            lell(124f,126f,6f,3f,lc(0xffaa97)); lell(196f,113f,6f,3f,lc(0xffaa97))
            lshape("M115 120 L102 120 M115 125 L103 128 M201 105 L211 101 M201 109 L212 108",light,1.6f)
            lshade("M83 150 Q80 132 98 125 Q109 122 123 132 Q135 135 145 145 L146 156 Q122 163 100 156 Z",
                lc(0x2b2b31),fur,125f,160f)
            lshape("M99 135 Q91 147 102 154",edge,1.7f)
            lshape("M108 148 Q108 132 124 132 Q143 132 151 147 Q155 159 143 161 Q137 165 129 161 Q112 163 108 155 Z",edge)
            lshade("M111 149 Q111 135 125 135 Q140 135 148 147 Q153 158 141 159 Q136 162 129 158 Q113 160 111 154 Z",
                lc(0xfff8e9),lc(0xe1d6c6),135f,162f)
            lshape("M129 158 Q132 155 130 151 M141 159 Q144 155 142 152",edge,1.8f)
            lshape("M227 151 L222 162 M266 150 L272 161",lc(0xad8c53),4f)
            lshape("M222 93 Q218 81 230 77 Q239 74 245 86 L241 94 Z M252 87 Q258 76 268 81 Q279 86 273 98 L266 97 Z",edge)
            lshade("M225 90 Q222 82 231 80 Q238 78 242 87 L238 92 Z M255 88 Q259 80 268 84 Q275 88 270 95 L265 94 Z",
                lc(0xe0bd77),lc(0x9d793d),79f,95f)
            lshape("M242 96 L242 91 Q248 87 255 91 L256 97 Z",lc(0xa98a50))
            lclock(249f,127f,35f,lc(0xb79658))
        }
    }
}

private fun DrawScope.lorb(x: Float, y: Float, r: Float) {
    drawCircle(Brush.verticalGradient(listOf(lc(0x579aff),lc(0x356aff),lc(0x184edc)),y-r,y+r),r,Offset(x,y))
    lell(x+r*.12f,y-r*.23f,r*.19f,r*.29f,lc(0xfffaeb))
    lell(x+r*.58f,y-r*.28f,r*.18f,r*.28f,lc(0xfffaeb))
    lell(x+r*.19f,y-r*.32f,r*.09f,r*.16f,lc(0x10203b))
    lell(x+r*.64f,y-r*.36f,r*.085f,r*.15f,lc(0x10203b))
    drawCircle(Color.White,r*.05f,Offset(x+r*.21f,y-r*.40f))
    drawCircle(Color.White,r*.05f,Offset(x+r*.66f,y-r*.43f))
}

private fun DrawScope.lstar(x: Float,y: Float,r: Float,c: Color) {
    lshape("M$x ${y-r*1.5f} Q${x+r*.12f} ${y-r*.12f} ${x+r} $y Q${x+r*.12f} ${y+r*.12f} $x ${y+r*1.5f} Q${x-r*.12f} ${y+r*.12f} ${x-r} $y Q${x-r*.12f} ${y-r*.12f} $x ${y-r*1.5f} Z",c)
}

/** Full-width night sea. Leave the left side clear for the live heading. */
@Composable internal fun LastCheckSea(modifier: Modifier) {
    val surface=androidx.compose.material3.MaterialTheme.colorScheme.surface
    Canvas(modifier) {
        val seam=lc(0x172746)
        drawRect(seam)
        val f=minOf(size.width/392f,size.height/148f)
        if(f<=0f) return@Canvas
        clipRect {
          translate(size.width-392f*f,size.height-210f*f) {
            scale(f,f,Offset.Zero) {
            drawRect(Brush.verticalGradient(listOf(seam,lc(0x20355b),lc(0x294476)),62f,167f),Offset(0f,62f),Size(392f,148f))
            for ((x,y,r) in listOf(
                listOf(228f,82f,2.6f),listOf(251f,69f,1.2f),listOf(278f,88f,1.8f),
                listOf(303f,67f,1.2f),listOf(332f,73f,1.2f),listOf(373f,70f,1.1f),
                listOf(361f,101f,2f),listOf(383f,78f,1f),listOf(242f,98f,1.1f)
            )) lstar(x,y,r,lc(0xe7e6d5))
            translate(0f,22f) {
            scale(.76f,.76f,Offset(343f,65f)) {
            drawCircle(Brush.radialGradient(listOf(Color(0x55ffe2a4),Color(0x00ffe2a4)),center=Offset(343f,65f),radius=23f),23f,Offset(343f,65f))
            lshape("M350 43 C370 61 358 85 339 86 Q328 86 323 79 C344 87 360 60 350 43 Z",lc(0xfff3d7))
            }
            }
            lshape("M0 158 Q35 150 71 158 T146 158 Q183 153 222 158 T299 157 Q345 147 392 151 L392 210 L0 210 Z",lc(0x304a78))
            translate(12f,0f) {
            lshade("M224 141 Q210 142 205 126 Q218 130 223 134 Q229 127 239 123 Q238 139 228 143 C229 166 251 159 270 150 C289 140 311 113 332 122 C351 131 332 156 312 165 Q282 177 255 168 Q231 165 224 141 Z",
                lc(0xdde9f6),lc(0xaec7e7),122f,172f)
            lshade("M224 139 Q210 139 205 126 Q218 130 223 134 Q229 127 239 123 Q238 136 226 141 C232 161 251 159 272 149 Q305 112 326 120 Q339 124 340 136 Q318 127 298 145 Q274 163 252 164 Q231 162 224 139 Z",
                lc(0xf5f8fa),lc(0xcbdcf0),120f,165f)
            lshape("M285 155 Q282 166 269 173 Q284 175 296 158 Q290 159 285 155 Z",lc(0xe6eff8))
            lshape("M296 158 Q287 171 273 173",lc(0xb5cbe6),.8f)
            lshape("M322 139 Q325 133 329 138",lc(0x344767),1.5f)
            lorb(277f,120f,19f)
            }
            lshape("M0 165 Q41 161 87 168 T173 167 Q215 164 253 170 Q287 173 328 166 T392 162 L392 210 L0 210 Z",Color(0xff253e69))
            lshape("M0 183 Q36 177 73 184 T144 188 Q179 180 218 186 T299 184 Q347 179 392 187 L392 210 L0 210 Z",lc(0x1b3154))
            lshape("M0 199 Q34 194 71 199 T145 204 Q181 205 219 198 T299 199 Q343 205 392 195 L392 210 L0 210 Z",lc(0x15263e))
            for ((x,y,w) in listOf(listOf(338f,162f,27f),listOf(349f,167f,18f),listOf(334f,173f,22f),listOf(345f,179f,13f),listOf(339f,185f,9f))) {
                lshape("M${x-w} $y Q$x ${y-1.8f} ${x+w} $y Q$x ${y+1.8f} ${x-w} $y Z",lc(0xd7d4b8))
            }
            lshape("M0 164 Q39 162 78 165 T155 165 M180 165 Q220 163 254 167 M273 164 Q306 161 323 162",lc(0x708bb1),.65f)
            for ((x,y,w) in listOf(listOf(47f,174f,12f),listOf(100f,171f,9f),listOf(159f,176f,13f),listOf(231f,176f,8f),listOf(287f,180f,10f))) {
                lshape("M${x-w} $y Q$x ${y-1.4f} ${x+w} $y Q$x ${y+1.4f} ${x-w} $y Z",lc(0x52719e))
            }
            translate(top=-14f) { seaEdge(surface) }
            }
          }
        }
    }
}

/** Circular sea badge with the clock overlapping the lower right edge. */
@Composable internal fun LastCheckStatus(modifier: Modifier) {
    val accent=androidx.compose.material3.MaterialTheme.colorScheme.primary
    Canvas(modifier){
        val r=size.minDimension/2f
        val pen=r*.085f
        fun p(x:Float,y:Float)=Offset(center.x+x*r,center.y+y*r)
        fun hand(x:Float,y:Float,x2:Float,y2:Float)=drawLine(accent,p(x,y),p(x2,y2),pen,StrokeCap.Round)
        drawCircle(accent.copy(alpha=.10f),r)
        drawArc(accent,184f,316f,false,p(-.55f,-.55f),androidx.compose.ui.geometry.Size(1.1f*r,1.1f*r),
            style=Stroke(pen,cap=StrokeCap.Round))
        hand(-.765f,-.20f,-.55f,-.01f)
        hand(-.55f,-.01f,-.34f,-.22f)
        hand(0f,-.30f,0f,0f)
        hand(0f,0f,.22f,.15f)
    }
}

@Composable internal fun LastCheckClassic(modifier: Modifier) {
    Canvas(modifier) {
        lfit(32f,32f) {
            drawCircle(lc(0x386aff),13f,Offset(15f,17f))
            drawArc(lc(0xe8efff),270f,83f,false,Offset(1f,3f),Size(28f,28f),
                style=Stroke(1.5f,cap=StrokeCap.Round))
            drawLine(Color.White,Offset(15f,17f),Offset(19f,10f),1.4f,StrokeCap.Round)
            drawLine(Color.White,Offset(15f,17f),Offset(23f,20f),1.4f,StrokeCap.Round)
        }
    }
}
