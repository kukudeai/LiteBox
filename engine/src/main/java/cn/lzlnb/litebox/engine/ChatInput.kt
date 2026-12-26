package cn.lzlnb.litebox.engine

import android.view.View
import android.view.ViewGroup
import android.widget.EditText

/** QQ's search field can precede the AIO in SplashActivity. Never select a generic EditText. */
internal object ChatInput {
    fun find(root:View,inputId:Int):EditText? {
        if(inputId==0)return null
        val matches=ArrayList<EditText>()
        fun visit(view:View) {
            if(!view.isAttachedToWindow || !view.isShown)return
            if(view is EditText && view.id==inputId)matches.add(view)
            if(view is ViewGroup)for(index in 0 until view.childCount)visit(view.getChildAt(index))
        }
        visit(root)
        // Two visible AIOs during a transition are ambiguous; leave both drafts alone.
        return matches.singleOrNull()
    }
}
