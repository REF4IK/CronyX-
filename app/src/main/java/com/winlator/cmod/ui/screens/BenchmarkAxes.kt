package com.winlator.cmod.ui.screens

import android.graphics.Paint
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

internal class BenchAxis(values: List<Double>, val unit: String, val color: Color, zero: Boolean = false) {
    private val valid = values.filter(Double::isFinite)
    val available = valid.isNotEmpty()
    private val min = valid.minOrNull() ?: 0.0
    private val max = valid.maxOrNull() ?: 0.0
    private val percent = unit == "%" && min >= 0 && max <= 100
    private val pad = maxOf((max-min)*.06, .02, if (max==min) .5 else 0.0)
    private val bottom = if (percent || zero) 0.0 else if(min>=0) maxOf(0.0,min-pad) else min-pad
    private val top = when { percent -> 100.0; zero -> maxOf(1.0,max); else -> max+pad }
    fun y(value:Double) = ((top-value)/(top-bottom)).toFloat()
    fun labels(count:Int):List<String> {
        if (!available) return emptyList()
        val precision = when { top-bottom<.4 -> 3; top-bottom<4 -> 2; top-bottom<40 -> 1; else -> 0 }
        return (0..count).map { i ->
            val v=top-(top-bottom)*i/count
            "%.${precision}f".format(v) + if(unit=="%") "%" else ""
        }
    }
}

/** The child receives only the plot area, keeping pointer input aligned with the data. */
@Composable internal fun BenchAxes(
    modifier: Modifier, axis: BenchAxis, end: Float, start: Float=0f,
    right: BenchAxis?=null, compact:Boolean=false, content:@Composable ()->Unit
) {
    val density=LocalDensity.current
    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=with(density){11.sp.toPx()} }
    val count=if(compact) 2 else 4
    val leftLabels=axis.labels(count)
    val rightLabels=right?.labels(count).orEmpty()
    fun margin(labels:List<String>,unit:String)=with(density) {
        ((labels+unit).maxOf { paint.measureText(it) }.toDp()+10.dp)
    }
    val l=margin(leftLabels,axis.unit)
    val r=if(right==null) 10.dp else margin(rightLabels,right.unit)
    val line=with(density){paint.textSize.toDp()}
    Box(modifier.drawBehind {
        val x0=l.toPx(); val x1=size.width-r.toPx()
        val y0=(line*2+6.dp).toPx(); val y1=size.height-(line*2+4.dp).toPx()
        if(x1<=x0 || y1<=y0) return@drawBehind
        val canvas=drawContext.canvas.nativeCanvas
        fun label(text:String,x:Float,y:Float,color:Color,align:Paint.Align) {
            paint.color=color.toArgb();paint.textAlign=align
            canvas.drawText(text,x,y-(paint.ascent()+paint.descent())/2,paint)
        }
        val gap=6.dp.toPx()
        label(axis.unit,x0-gap,paint.textSize,axis.color,Paint.Align.RIGHT)
        if(right!=null) label(right.unit,x1+gap,paint.textSize,right.color,Paint.Align.LEFT)
        for(i in 0..count) {
            val y=y0+(y1-y0)*i/count
            drawLine(axis.color.copy(alpha=.22f),Offset(x0,y),Offset(x1,y),1.dp.toPx())
            leftLabels.getOrNull(i)?.let { label(it,x0-gap,y,axis.color,Paint.Align.RIGHT) }
            rightLabels.getOrNull(i)?.let { label(it,x1+gap,y,right!!.color,Paint.Align.LEFT) }
        }
        val first=ceil(start).toInt(); val last=floor(end).toInt()
        val ticks=min(last-first,((x1-x0)/(paint.measureText("00:00")+10.dp.toPx())).toInt().coerceIn(1,5))
        for(i in 0..ticks) {
            val s=first+((last-first)*i.toFloat()/max(1,ticks)).roundToInt()
            val x=x0+(x1-x0)*(s-start)/max(1f,end-start)
            val text="%d:%02d".format(s/60,s%60)
            val half=paint.measureText(text)/2
            label(text,x.coerceIn(half,size.width-half),size.height-paint.textSize,axis.color,Paint.Align.CENTER)
        }
    }.absolutePadding(left=l,right=r,top=line*2+6.dp,bottom=line*2+4.dp)) { content() }
}
