package com.zero.agent.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ZeroTermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getStringExtra(ZeroTermuxBridge.EXTRA_REQUEST_ID) ?: return
        val resultBundle = intent.getBundleExtra("result")
        val stdout = resultBundle?.getString("stdout") ?: ""
        val stderr = resultBundle?.getString("stderr") ?: ""
        val exitCode = resultBundle?.getInt("exitCode", -1) ?: -1
        val err = resultBundle?.getInt("err", 0) ?: 0
        val errmsg = resultBundle?.getString("errmsg") ?: ""

        ZeroTermuxBridge.completeRequest(
            requestId = requestId,
            result = TermuxResult(
                ok = (err == 0 && exitCode == 0),
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                errCode = err,
                errMsg = errmsg
            )
        )
    }
}
