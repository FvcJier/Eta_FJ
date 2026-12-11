package io.github.mangi.eta.security

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import io.github.mangi.eta.R

/**
 * 外发域名确认页。
 *
 * 只用系统 View 搭建（不引入任何新依赖）。命中非白名单域名时由 [EgressGuard] 拉起，
 * 用户选择「本次放行」「记住该域名」或「拒绝」。页面只展示主机名，不展示路径、查询串或请求体，
 * 窗口带 [WindowManager.LayoutParams.FLAG_SECURE]，确认内容不进入最近任务缩略图。
 */
internal class EgressConfirmActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        val ticket = EgressGuard.queue.pending().firstOrNull { it.id == intent.getLongExtra(EXTRA_TICKET_ID, -1L) }
        if (ticket == null) {
            finish()
            return
        }
        setContentView(buildContent(ticket))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 页面被系统回收时不能留下无限等待的请求；按拒绝处理。
        val id = intent?.getLongExtra(EXTRA_TICKET_ID, -1L) ?: -1L
        if (id > 0L && isFinishing) EgressGuard.resolve(id, granted = false)
    }

    private fun buildContent(ticket: EgressTicket): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val remember = CheckBox(this).apply {
            text = getString(R.string.v41_security_egress_remember)
            setTextColor(0xB3FFFFFF.toInt())
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(40), dp(24), dp(24))
            setBackgroundColor(0xFF101014.toInt())
            addView(
                TextView(this@EgressConfirmActivity).apply {
                    text = getString(R.string.v41_security_egress_confirm_title)
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 20f
                },
            )
            addView(
                TextView(this@EgressConfirmActivity).apply {
                    text = ticket.host.ifBlank {
                        getString(R.string.v41_security_egress_reason_unparseable)
                    }
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 18f
                    setPadding(0, dp(16), 0, dp(8))
                },
            )
            addView(
                TextView(this@EgressConfirmActivity).apply {
                    text = "${EgressGuard.purposeText(ticket.purpose)} · ${EgressGuard.reasonText(ticket.reason)}"
                    setTextColor(0xB3FFFFFF.toInt())
                    textSize = 14f
                    setPadding(0, 0, 0, dp(16))
                },
            )
            addView(remember)
            addView(
                Button(this@EgressConfirmActivity).apply {
                    text = getString(R.string.v41_security_egress_allow_once)
                    setOnClickListener { resolve(ticket.id, true, remember.isChecked) }
                },
            )
            addView(
                Button(this@EgressConfirmActivity).apply {
                    text = getString(R.string.v41_security_egress_deny)
                    setOnClickListener { resolve(ticket.id, false, false) }
                },
            )
        }
    }

    private fun resolve(id: Long, granted: Boolean, remember: Boolean) {
        EgressGuard.resolve(id, granted, remember)
        finish()
    }

    internal companion object {
        private const val EXTRA_TICKET_ID = "io.github.mangi.eta.security.extra.EGRESS_TICKET_ID"

        /** 把最早一条待确认请求拉到前台；没有待确认请求时什么也不做。 */
        fun present(ticket: EgressTicket) {
            val activity = AppLockController.currentActivity() ?: return
            if (activity is EgressConfirmActivity) return
            if (activity.isFinishing || activity.isDestroyed) return
            runCatching {
                activity.startActivity(
                    Intent(activity, EgressConfirmActivity::class.java)
                        .putExtra(EXTRA_TICKET_ID, ticket.id)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
        }

        fun presentPending(activity: Activity) {
            val ticket = EgressGuard.queue.pending().firstOrNull() ?: return
            if (activity is EgressConfirmActivity) return
            runCatching {
                activity.startActivity(
                    Intent(activity, EgressConfirmActivity::class.java)
                        .putExtra(EXTRA_TICKET_ID, ticket.id)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
        }

        fun intent(context: Context, ticketId: Long): Intent =
            Intent(context, EgressConfirmActivity::class.java)
                .putExtra(EXTRA_TICKET_ID, ticketId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
