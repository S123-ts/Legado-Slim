package io.legado.app.ui.widget.dialog

import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner

/**
 * 底部输入/列表面板的结果回调宿主：面板确认/选择后按稳定 [action] 分发到当前宿主实例。
 * 宿主在创建时调用 [restoreBottomDialogs]，为界面重建后恢复出来的面板重新注册结果监听，
 * 避免旋转/字号变化重建后回调随旧实例丢失（P2-10）。
 */
interface BottomDialogHost {
    fun onBottomDialogResult(action: String, payload: Bundle, result: Bundle)
}

internal const val ARG_DIALOG_ACTION = "bottomDialogAction"
internal const val ARG_DIALOG_PAYLOAD = "bottomDialogPayload"
internal const val ARG_DIALOG_HOST = "bottomDialogHost"
internal const val HOST_TAG_ACTIVITY = "activity"
private const val HOST_TAG_FRAGMENT_PREFIX = "fragment:"

/** 面板携带的请求描述，供重建后按宿主重新绑定结果监听 */
interface BottomDialogRequestCarrier {
    val requestKey: String
    val dialogAction: String
    val dialogPayload: Bundle
    val dialogHostTag: String
}

internal fun fragmentHostTag(fragment: Fragment): String =
    HOST_TAG_FRAGMENT_PREFIX + (fragment.tag ?: fragment.id.toString())

internal fun registerBottomDialogResult(
    manager: FragmentManager,
    owner: LifecycleOwner,
    requestKey: String,
    action: String,
    payload: Bundle,
) {
    val host = owner as? BottomDialogHost ?: return
    // 重建后可能再次绑定同一个 key，先清旧监听避免重复回调
    manager.clearFragmentResultListener(requestKey)
    manager.setFragmentResultListener(requestKey, owner) { _, result ->
        host.onBottomDialogResult(action, payload, result)
    }
}

/** Activity 宿主重建后重新绑定已恢复面板的结果监听 */
fun FragmentActivity.restoreBottomDialogs() {
    if (this !is BottomDialogHost) return
    bindRestoredDialogs(supportFragmentManager, this, HOST_TAG_ACTIVITY)
}

/** Fragment 宿主重建后重新绑定已恢复面板的结果监听 */
fun Fragment.restoreBottomDialogs() {
    if (this !is BottomDialogHost) return
    bindRestoredDialogs(
        requireActivity().supportFragmentManager,
        this,
        fragmentHostTag(this)
    )
}

private fun bindRestoredDialogs(
    manager: FragmentManager,
    owner: LifecycleOwner,
    hostTag: String,
) {
    manager.fragments.forEach { fragment ->
        val carrier = fragment as? BottomDialogRequestCarrier ?: return@forEach
        if (carrier.requestKey.isEmpty() || carrier.dialogHostTag != hostTag) return@forEach
        registerBottomDialogResult(
            manager, owner, carrier.requestKey, carrier.dialogAction, carrier.dialogPayload
        )
    }
}
