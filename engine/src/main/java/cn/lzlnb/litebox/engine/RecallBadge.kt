package cn.lzlnb.litebox.engine

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** A measured footer in QQ's content column; never draws over the whole row. */
internal object RecallBadge {
    private val bodyCache=java.util.WeakHashMap<android.graphics.drawable.Drawable.ConstantState,LinkedHashMap<String,IntArray>>()
    private fun label(column:LinearLayout,text:String,config:JSONObject):TextView {
        val density=column.resources.displayMetrics.density
        val foreground=config.optString("wz","#FFFFFF")
        val background=config.optString("bj","#D1D1D3")
        return TextView(column.context).apply {
            this.text=text
            textSize=12f;includeFontPadding=false;setSingleLine();ellipsize=TextUtils.TruncateAt.MIDDLE
            maxWidth=minOf((280*density).toInt(),(column.resources.displayMetrics.widthPixels*.72f).toInt())
            setTextColor(Color.parseColor(foreground))
            this.background=GradientDrawable().apply { setColor(Color.parseColor(background));cornerRadius=100*density }
            setPadding((9*density).toInt(),(3*density).toInt(),(9*density).toInt(),(3*density).toInt())
            isClickable=false;isLongClickable=false;isFocusable=false
        }
    }

    private fun gap(config:JSONObject,density:Float)=(config.optInt("jl",6).coerceIn(0,100)*density).toInt()

    fun attachImage(column:LinearLayout,image:View,config:JSONObject):View? {
        if(column.orientation!=LinearLayout.VERTICAL || image.width<=0 || image.height<=0)return null
        val density=column.resources.displayMetrics.density
        val bounds=Rect(0,0,image.width,image.height)
        column.offsetDescendantRectToMyCoords(image,bounds)
        var root=image
        while(root.parent!==column)root=root.parent as? View ?: return null
        val inset=if(column.indexOfChild(root)==column.childCount-1 && column.dividerDrawable==null)
            root.bottom-bounds.bottom+((root.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0) else 0
        // QQ 图片容器按父级宽度测量。用等宽行承载短标签，避免整张图片被压成标签宽度。
        val footer=FrameLayout(column.context)
        footer.addView(label(column,"闪图",config),FrameLayout.LayoutParams(-2,-2,Gravity.LEFT).apply {
            leftMargin=(bounds.left-column.paddingLeft).coerceAtLeast(0)
        })
        column.addView(footer,LinearLayout.LayoutParams(-1,-2).apply {
            topMargin=gap(config,density)-inset
            bottomMargin=(2*density).toInt()
        })
        return footer
    }

    fun attach(column:LinearLayout,text:String,outgoing:Boolean,config:JSONObject):TextView? {
        if(column.orientation!=LinearLayout.VERTICAL)return null
        val density=column.resources.displayMetrics.density
        val gap=gap(config,density)
        // QQ can wrap the bubble in transparent, padded containers. Follow only
        // unambiguous wrappers; a bubble's own padding belongs to its text.
        var anchor:View?=null
        for(i in 0 until column.childCount)if(column.getChildAt(i).visibility!=View.GONE){anchor=column.getChildAt(i);break}
        val root=anchor
        var left=0;var right=0;var depth=0
        while(anchor!=null && depth++<4) {
            (anchor.layoutParams as? ViewGroup.MarginLayoutParams)?.let { left+=it.leftMargin;right+=it.rightMargin }
            val wrapper=anchor as? ViewGroup ?: break
            if(wrapper.background!=null)break
            left+=wrapper.paddingLeft;right+=wrapper.paddingRight
            var next:View?=null;var count=0
            for(i in 0 until wrapper.childCount)if(wrapper.getChildAt(i).visibility!=View.GONE){next=wrapper.getChildAt(i);count++}
            if(count!=1)break
            anchor=next
        }
        val label=label(column,text,config)
        column.addView(label,LinearLayout.LayoutParams(-2,-2).apply {
            gravity=if(column.layoutParams?.width==-1)Gravity.CENTER_HORIZONTAL else if(outgoing)Gravity.RIGHT else Gravity.LEFT
            leftMargin=left;rightMargin=right
            topMargin=gap;bottomMargin=(2*density).toInt()
        })
        if(root!=null && column.layoutParams?.width!=-1) {
            val baseLeft=left;val baseRight=right;val baseGap=gap;val maxWidth=label.maxWidth
            var queued=false
            val listener=View.OnLayoutChangeListener { _,_,_,_,_,_,_,_,_ ->
                if(runCatching { align(column,label,root,outgoing,baseLeft,baseRight,baseGap,maxWidth) }.getOrDefault(false) && !queued) {
                    // Coalesce the corrective traversal; unchanged layouts do
                    // not enqueue work, and a removed footer cannot affect QQ.
                    queued=true
                    label.postOnAnimation { queued=false;if(label.parent===column)label.requestLayout() }
                }
            }
            // The listener belongs to the footer, including pre-bound views
            // which may be removed before ever attaching to a window.
            label.addOnLayoutChangeListener(listener)
            // Already measured rows can place the new footer correctly on its
            // first traversal, without a visible intermediate position.
            runCatching { align(column,label,root,outgoing,baseLeft,baseRight,baseGap,maxWidth) }
        }
        return label
    }
    private fun align(column:LinearLayout,label:TextView,root:View,outgoing:Boolean,left:Int,right:Int,gap:Int,maxWidth:Int):Boolean {
        if(label.parent!==column || root.parent!==column || column.width<=0 || root.height<=0)return false
        val params=label.layoutParams as? LinearLayout.LayoutParams ?: return false
        var targetLeft=left;var targetRight=right;var targetGap=gap
        val body=backgroundBody(root)
        if(body!=null) {
            val rect=body.second
            column.offsetDescendantRectToMyCoords(body.first,rect)
            if(rect.left>=column.paddingLeft && rect.right<=column.width-column.paddingRight && rect.top>=0 && rect.bottom>rect.top) {
                if(outgoing){targetLeft=0;targetRight=column.width-column.paddingRight-rect.right}
                else {targetLeft=rect.left-column.paddingLeft;targetRight=0}
                var last:View?=null
                for(i in 0 until column.childCount)column.getChildAt(i).let { if(it!==label && it.visibility!=View.GONE)last=it }
                // Close only the background's transparent bottom. An existing
                // independent footer keeps its own reserved place in the row.
                if(last===root && column.dividerDrawable==null)targetGap=rect.bottom+gap-root.bottom-((root.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0)
            }
        }
        var changed=false
        if(params.leftMargin!=targetLeft || params.rightMargin!=targetRight || params.topMargin!=targetGap) {
            params.leftMargin=targetLeft;params.rightMargin=targetRight;params.topMargin=targetGap
            label.layoutParams=params;changed=true
        }
        val available=column.width-column.paddingLeft-column.paddingRight-targetLeft-targetRight
        val targetWidth=if(outgoing)minOf(maxWidth,maxOf(1,available)) else maxWidth
        if(label.maxWidth!=targetWidth){label.maxWidth=targetWidth;changed=true}
        return changed
    }
    private fun backgroundBody(root:View):Pair<View,android.graphics.Rect>? {
        if(root.width<=0 || root.height<=0)return null
        val queue=java.util.ArrayDeque<Pair<View,Int>>();queue.add(root to 0)
        val candidates=ArrayList<View>();var visited=0
        while(queue.isNotEmpty() && visited++<96) {
            val (view,depth)=queue.removeFirst()
            if(view.visibility!=View.VISIBLE)continue
            if(view.background!=null && view.width*2>=root.width && view.height*2>=root.height)candidates.add(view)
            if(view is ViewGroup && depth<8)for(i in 0 until view.childCount) {
                if(queue.size+visited>=96)break
                queue.addLast(view.getChildAt(i) to depth+1)
            }
        }
        candidates.sortByDescending { it.width.toLong()*it.height }
        for(i in 0 until minOf(candidates.size,8)) {
            val view=candidates[i]
            opaqueBody(view)?.let { return view to it }
        }
        return null
    }
    private fun opaqueBody(view:View):android.graphics.Rect? {
        val source=view.background ?: return null
        val state=source.constantState ?: return null
        val width=view.width;val height=view.height
        if(width !in 3..16384 || height !in 3..16384)return null
        val key="$width:$height:${source.state.contentHashCode()}:${source.level}:${source.alpha}:${source.layoutDirection}"
        synchronized(bodyCache) { bodyCache[state]?.get(key) }?.let { return if(it.size==4)android.graphics.Rect(it[0],it[1],it[2],it[3]) else null }
        val result=runCatching {
            // Supplying Resources here can rescale an already instantiated
            // drawable's pixel insets to another density.
            var copy=state.newDrawable()
            if(copy===source)return@runCatching IntArray(0)
            copy=copy.mutate()
            if(copy===source)return@runCatching IntArray(0)
            copy.setState(source.state.clone());copy.setLevel(source.level);copy.alpha=source.alpha;copy.setLayoutDirection(source.layoutDirection)
            val edge=maxOf(width,height)
            val sampleWidth=if(edge<=256)width else maxOf(1,width*256/edge)
            val sampleHeight=if(edge<=256)height else maxOf(1,height*256/edge)
            if(sampleWidth<3 || sampleHeight<3)return@runCatching IntArray(0)
            val bitmap=android.graphics.Bitmap.createBitmap(sampleWidth,sampleHeight,android.graphics.Bitmap.Config.ARGB_8888)
            try {
                val canvas=android.graphics.Canvas(bitmap)
                canvas.scale(sampleWidth.toFloat()/width,sampleHeight.toFloat()/height)
                // Bounds/state mutations are confined to the independent copy.
                copy.setBounds(0,0,width,height);copy.draw(canvas)
                val pixels=IntArray(sampleWidth*sampleHeight)
                bitmap.getPixels(pixels,0,sampleWidth,0,0,sampleWidth,sampleHeight)
                val lefts=ArrayList<Int>();val rights=ArrayList<Int>();val tops=ArrayList<Int>();val bottoms=ArrayList<Int>()
                for(i in 0..8) {
                    val y=(sampleHeight-1)*(i+6)/20;var first=-1;var last=-1
                    for(x in 0 until sampleWidth)if(pixels[y*sampleWidth+x] ushr 24>=192){if(first<0)first=x;last=x+1}
                    if(first>=0){lefts.add(first);rights.add(last)}
                    val x=(sampleWidth-1)*(i+6)/20;first=-1;last=-1
                    for(row in 0 until sampleHeight)if(pixels[row*sampleWidth+x] ushr 24>=192){if(first<0)first=row;last=row+1}
                    if(first>=0){tops.add(first);bottoms.add(last)}
                }
                if(lefts.size<5 || tops.size<5)return@runCatching IntArray(0)
                lefts.sort();rights.sort();tops.sort();bottoms.sort()
                val l=lefts[lefts.size/2]*width/sampleWidth;val r=(rights[rights.size/2].toLong()*width+sampleWidth-1).div(sampleWidth).toInt()
                val t=tops[tops.size/2]*height/sampleHeight;val b=(bottoms[bottoms.size/2].toLong()*height+sampleHeight-1).div(sampleHeight).toInt()
                if(r<=l || b<=t)IntArray(0) else intArrayOf(l,t,r,b)
            } finally { bitmap.recycle() }
        }.getOrDefault(IntArray(0))
        synchronized(bodyCache) {
            if(bodyCache.size>=64 && !bodyCache.containsKey(state))bodyCache.clear()
            val entries=bodyCache.getOrPut(state){LinkedHashMap()}
            if(entries.size>=8)entries.remove(entries.keys.first())
            entries[key]=result
        }
        return if(result.size==4)android.graphics.Rect(result[0],result[1],result[2],result[3]) else null
    }
}
