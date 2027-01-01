package dev.jishu.agent

import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRiskPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按 action 分级的定级表 + 类别授权粒度。
 * 导航/拉取/只读降 MEDIUM（折中档放行、严格档仍问），
 * 输入/点击/push/改系统保持 HIGH（永不因档位放行），未知一律 HIGH。
 */
class ToolRiskPolicyTest {

    @Test
    fun uiAction_navIsMedium_inputClickLockHigh() {
        for (a in listOf("back", "home", "recents", "notifications", "swipe", "open_app")) {
            assertEquals(a, Risk.MEDIUM, ToolRiskPolicy.uiActionRisk(a))
        }
        for (a in listOf(
            "click_text", "click_id", "click_desc", "tap", "long_press", "input", "lock",
        )) {
            assertEquals(a, Risk.HIGH, ToolRiskPolicy.uiActionRisk(a))
        }
        // 未知/空 action 不降级
        assertEquals(Risk.HIGH, ToolRiskPolicy.uiActionRisk("scroll"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.uiActionRisk(""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.uiActionRisk("  "))
    }

    @Test
    fun gitRemote_clonePullMedium_pushPrHigh() {
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.gitRemoteRisk("clone"))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.gitRemoteRisk("pull"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.gitRemoteRisk("push"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.gitRemoteRisk("pr"))
        // fetch 工具并不支持，未知 action 按 HIGH
        assertEquals(Risk.HIGH, ToolRiskPolicy.gitRemoteRisk("fetch"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.gitRemoteRisk(""))
    }

    @Test
    fun vdisplay_listLow_resizeMedium_restHigh() {
        assertEquals(Risk.LOW, ToolRiskPolicy.vdisplayRisk("list", true))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.vdisplayRisk("resize", true))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.vdisplayRisk("launch", false))
        // launch 默认 isolate=true：禁通知+拒音频焦点，HIGH
        assertEquals(Risk.HIGH, ToolRiskPolicy.vdisplayRisk("launch", true))
        assertEquals(Risk.HIGH, ToolRiskPolicy.vdisplayRisk("create", true))
        assertEquals(Risk.HIGH, ToolRiskPolicy.vdisplayRisk("destroy", true))
        assertEquals(Risk.HIGH, ToolRiskPolicy.vdisplayRisk("isolate", true))
        assertEquals(Risk.HIGH, ToolRiskPolicy.vdisplayRisk("bogus", true))
    }

    @Test
    fun sysCtl_readOnlyMedium_writeHigh() {
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.sysCtlRisk("settings get system brightness", ""))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.sysCtlRisk("getprop ro.build.id", ""))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.sysCtlRisk("pm list packages", ""))
        // dumpsys 按服务粒度：只读服务 MEDIUM，写子命令 HIGH
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.sysCtlRisk("dumpsys wifi", ""))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.sysCtlRisk("dumpsys activity activities", ""))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.sysCtlRisk("dumpsys package com.example.app", ""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("dumpsys deviceidle whitelist +com.x", ""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("dumpsys batterystats --reset", ""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("dumpsys activity set-inactive com.x true", ""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("dumpsys unknownsvc", ""))
        // 写命令 HIGH；verify_cmd 藏写命令也 HIGH；复合命令不算只读
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("settings put system brightness 1", ""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("getprop x", "settings put system y 1"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("settings get system x; rm -rf /", ""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("svc wifi enable", ""))
        assertEquals(Risk.HIGH, ToolRiskPolicy.sysCtlRisk("", ""))
    }

    @Test
    fun buildApk_alwaysHigh_envSplit() {
        assertEquals(Risk.HIGH, ToolRiskPolicy.buildApkRisk())
        assertEquals(Risk.LOW, ToolRiskPolicy.envRisk("status"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.envRisk("prepare"))
        // apt_mirror 是 root 换源+apt update，旧实现误判 LOW
        assertEquals(Risk.HIGH, ToolRiskPolicy.envRisk("apt_mirror"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.envRisk("bogus"))
        assertEquals(Risk.LOW, ToolRiskPolicy.appRisk("list"))
        assertEquals(Risk.MEDIUM, ToolRiskPolicy.appRisk("launch"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.appRisk("clear"))
        assertEquals(Risk.HIGH, ToolRiskPolicy.appRisk("bogus"))
    }

    @Test
    fun grantScope_categoriesAreSeparated() {
        assertEquals("nav", ToolRiskPolicy.grantScope("ui_action", Risk.MEDIUM, "swipe"))
        assertEquals("click", ToolRiskPolicy.grantScope("ui_action", Risk.HIGH, "tap"))
        assertEquals("input", ToolRiskPolicy.grantScope("ui_action", Risk.HIGH, "input"))
        // lock 与未知动作不给记
        assertNull(ToolRiskPolicy.grantScope("ui_action", Risk.HIGH, "lock"))
        assertNull(ToolRiskPolicy.grantScope("ui_action", Risk.HIGH, "bogus"))
        assertEquals("fetch", ToolRiskPolicy.grantScope("git_remote", Risk.MEDIUM, "clone"))
        assertEquals("push", ToolRiskPolicy.grantScope("git_remote", Risk.HIGH, "push"))
        assertEquals("pr", ToolRiskPolicy.grantScope("git_remote", Risk.HIGH, "pr"))
        assertEquals("act:destroy", ToolRiskPolicy.grantScope("vdisplay", Risk.HIGH, "destroy"))
        assertEquals("read", ToolRiskPolicy.grantScope("sys_ctl", Risk.MEDIUM, ""))
        assertNull(ToolRiskPolicy.grantScope("sys_ctl", Risk.HIGH, ""))
        assertEquals("act:prepare", ToolRiskPolicy.grantScope("build_env", Risk.HIGH, "prepare"))
        // bg 非 start 按 action 记，start 不给类别（走命令前缀）
        assertEquals("act:kill", ToolRiskPolicy.grantScope("bg", Risk.MEDIUM, "kill"))
        assertEquals("act:list", ToolRiskPolicy.grantScope("bg", Risk.MEDIUM, "list"))
        assertNull(ToolRiskPolicy.grantScope("bg", Risk.MEDIUM, "start"))
        // build 按项目记：同项目同 scope，换项目不同，空目录不给记
        val a = ToolRiskPolicy.grantScope("build_apk", Risk.HIGH, "", "/root/work/a")
        val b = ToolRiskPolicy.grantScope("build_apk", Risk.HIGH, "", "/root/work/b")
        assertTrue(a != null && a.startsWith("proj:"))
        assertTrue(a != b)
        assertNull(ToolRiskPolicy.grantScope("build_apk", Risk.HIGH, "", ""))
    }

    @Test
    fun scopeGrant_doesNotLeakAcrossCategoriesOrRisk() {
        val navKey = ApprovalPolicy.scopeKey("ui_action", Risk.MEDIUM, "nav")
        val allowed = setOf(navKey)
        // 导航类已授权：同类不再问
        assertFalse(
            ApprovalPolicy.needApproval(
                "ui_action", Risk.MEDIUM, 0, allowed, emptyMap(), scope = "nav",
            )
        )
        // 输入类（HIGH + input 类别）不被导航授权连带放行
        assertTrue(
            ApprovalPolicy.needApproval(
                "ui_action", Risk.HIGH, 0, allowed, emptyMap(), scope = "input",
            )
        )
        // 折中档放行 MEDIUM 导航，但 HIGH 输入永不因档位放行
        assertFalse(
            ApprovalPolicy.needApproval("ui_action", Risk.MEDIUM, 1, emptySet(), emptyMap())
        )
        assertTrue(
            ApprovalPolicy.needApproval("ui_action", Risk.HIGH, 1, emptySet(), emptyMap())
        )
    }

    @Test
    fun legacyWholeToolGrants_noLongerPass() {
        // 旧版整工具永久授权：ui_action/git_remote/vdisplay/build_apk 全部失效，
        // 不能悄悄放行输入/push/销毁/任意项目构建
        for (tool in listOf("ui_action", "git_remote", "vdisplay", "build_apk", "sys_ctl", "build_env", "app")) {
            assertFalse(tool, ApprovalPolicy.allowToolLevelGrant(tool, Risk.HIGH))
            assertFalse(tool, ApprovalPolicy.allowToolLevelGrant(tool, Risk.MEDIUM))
            val legacy = setOf(ApprovalPolicy.key(tool, Risk.HIGH))
            assertTrue(
                tool,
                ApprovalPolicy.needApproval(tool, Risk.HIGH, 0, legacy, emptyMap()),
            )
        }
        // 设置页列表要能看出旧授权已失效
        assertTrue(
            ApprovalPolicy.describeKey("ui_action#HIGH").contains("已失效")
        )
        // 类别授权在列表里显示范围而不是原始 scope
        assertTrue(
            ApprovalPolicy.describeKey("ui_action#MEDIUM#scope:nav").contains("导航")
        )
    }

    @Test
    fun sysCtlApprovalCommand_includesVerifyAndRoot() {
        // 影子字段：verify_cmd 换命令、root 翻转都必须换授权键
        val base = ToolRiskPolicy.sysCtlApprovalCommand(
            "settings put system x 1", "", root = true,
        )
        val shadow = ToolRiskPolicy.sysCtlApprovalCommand(
            "settings put system x 1", "rm -rf /data/x", root = true,
        )
        val noRoot = ToolRiskPolicy.sysCtlApprovalCommand(
            "settings put system x 1", "", root = false,
        )
        assertTrue(base != shadow)
        assertTrue(base != noRoot)
        // 推断的读回也进键：显式写同款 verify 与不写等价
        assertEquals(
            base,
            ToolRiskPolicy.sysCtlApprovalCommand(
                "settings put system x 1", "settings get system x", root = true,
            ),
        )
    }
}
