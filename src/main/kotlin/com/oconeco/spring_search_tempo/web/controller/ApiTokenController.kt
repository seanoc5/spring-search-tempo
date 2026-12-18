package com.oconeco.spring_search_tempo.web.controller

import com.oconeco.spring_search_tempo.base.ApiTokenService
import com.oconeco.spring_search_tempo.base.util.UserRoles
import com.oconeco.spring_search_tempo.base.util.WebUtils
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * UI for personal access tokens (issue #180): `/profile/tokens` for the signed-in user,
 * `/system/tokens` (ADMIN, via the system-path ADMIN rule) to see and revoke anyone's.
 */
@Controller
class ApiTokenController(private val apiTokenService: ApiTokenService) {

    @GetMapping("/profile/tokens")
    fun mine(auth: Authentication, model: Model): String {
        model.addAttribute("tokens", apiTokenService.listFor(auth.name))
        model.addAttribute("adminView", false)
        return "profile/tokens"
    }

    @PostMapping("/profile/tokens")
    fun create(
        auth: Authentication,
        @RequestParam name: String,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) expires: LocalDate?,
        redirectAttributes: RedirectAttributes
    ): String {
        if (name.isBlank()) {
            redirectAttributes.addFlashAttribute(WebUtils.MSG_ERROR, "Token name is required")
            return "redirect:/profile/tokens"
        }
        val expiresAt: OffsetDateTime? = expires?.plusDays(1)?.atStartOfDay()?.atOffset(ZoneOffset.UTC)
        return try {
            val created = apiTokenService.create(auth.name, name, expiresAt)
            // Flash attributes survive exactly one redirect, so the secret is shown once.
            redirectAttributes.addFlashAttribute("newToken", created.token)
            redirectAttributes.addFlashAttribute("newTokenName", created.metadata.name)
            "redirect:/profile/tokens"
        } catch (e: org.springframework.web.server.ResponseStatusException) {
            redirectAttributes.addFlashAttribute(WebUtils.MSG_ERROR, e.reason ?: "Invalid token request")
            "redirect:/profile/tokens"
        }
    }

    @PostMapping("/profile/tokens/{id}/revoke")
    fun revoke(@PathVariable id: Long, auth: Authentication, redirectAttributes: RedirectAttributes): String {
        revokeAndFlash(id, auth, redirectAttributes)
        return "redirect:/profile/tokens"
    }

    @GetMapping("/system/tokens")
    fun all(model: Model): String {
        model.addAttribute("tokens", apiTokenService.listAll())
        model.addAttribute("adminView", true)
        return "profile/tokens"
    }

    @PostMapping("/system/tokens/{id}/revoke")
    fun revokeAny(@PathVariable id: Long, auth: Authentication, redirectAttributes: RedirectAttributes): String {
        revokeAndFlash(id, auth, redirectAttributes)
        return "redirect:/system/tokens"
    }

    private fun revokeAndFlash(id: Long, auth: Authentication, ra: RedirectAttributes) {
        val isAdmin = auth.authorities.any { it.authority == UserRoles.ADMIN }
        if (apiTokenService.revoke(id, auth.name, isAdmin)) {
            ra.addFlashAttribute(WebUtils.MSG_SUCCESS, "Token revoked")
        } else {
            ra.addFlashAttribute(WebUtils.MSG_ERROR, "Token not found")
        }
    }
}
