package com.jidan.receiving.ui.widgets

import android.graphics.Typeface
import com.google.android.material.button.MaterialButton

private val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
private val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

/**
 * 写明还缺什么、照样能点的按钮（建单“还差 N 步”、规则弹层“最多两位小数”这类）：与 Web `.btn.todo` 同一套弱化样式，
 * 凹面底、1dp 细线边、次级灰字、400 字重；齐了是炭黑底白字 500。底、边、字色在 btn_*_action 的 activated 状态里，字重在这里换。
 * 只管样子：能不能点、点了做什么由调用方定。真正不可用的按钮（isEnabled = false）仍是不可用的灰。
 */
fun MaterialButton.showTodo(todo: Boolean) {
    isActivated = todo
    typeface = if (todo) REGULAR else MEDIUM
}
