package com.oconeco.spring_search_tempo.base.config

import com.oconeco.spring_search_tempo.base.model.BasicUserDetails
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken

/** Authentication produced by a personal access token; marks the request as token-authenticated. */
class ApiTokenAuthentication(
    principal: BasicUserDetails,
    val tokenId: Long,
    val tokenName: String
) : UsernamePasswordAuthenticationToken(principal, null, principal.authorities)
