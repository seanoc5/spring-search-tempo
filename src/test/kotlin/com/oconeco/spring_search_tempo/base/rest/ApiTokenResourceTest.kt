package com.oconeco.spring_search_tempo.base.rest

import com.oconeco.spring_search_tempo.SpringSearchTempoApplication
import com.oconeco.spring_search_tempo.base.config.BaseIT
import com.oconeco.spring_search_tempo.base.domain.SpringRole
import com.oconeco.spring_search_tempo.base.domain.SpringUser
import com.oconeco.spring_search_tempo.base.repos.SpringUserRepository
import com.oconeco.spring_search_tempo.base.repos.SpringRoleRepository
import io.restassured.RestAssured
import io.restassured.http.ContentType
import org.hamcrest.Matchers.hasSize
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus

/** End-to-end token auth (issue #180): ADMIN vs USER routes, revoke, disable, demotion. */
@SpringBootTest(
    classes = [SpringSearchTempoApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
class ApiTokenResourceTest : BaseIT() {

    @Autowired lateinit var users: SpringUserRepository
    @Autowired lateinit var roles: SpringRoleRepository

    private fun makeUser(label: String, role: String): SpringUser {
        val u = users.save(SpringUser().apply {
            this.label = label; enabled = true
            password = "{bcrypt}\$2a\$10\$FMzmOkkfbApEWxS.4XzCKOR7EbbiwzkPEyGgYh6uQiPxurkpzRMa6"
        })
        roles.save(SpringRole().apply { this.label = role; springUser = u })
        return u
    }

    /** Creates a token for [label] through the API, signed in with basic auth as that user. */
    private fun mintToken(label: String): Pair<String, Int> {
        val r = RestAssured.given().auth().preemptive().basic(label, PASSWORD)
            .contentType(ContentType.JSON).body("""{"name":"it-$label"}""")
            .post("/api/tokens").then().statusCode(HttpStatus.CREATED.value())
            .body("token", startsWith("sst_")).extract()
        return r.path<String>("token") to r.path<Int>("metadata.id")
    }

    private fun get(token: String, path: String) =
        RestAssured.given().auth().none().header("Authorization", "Bearer $token").get(path)

    @Test
    fun adminTokenReachesAdminRoute_userTokenGets403() {
        makeUser("tadmin", "ROLE_ADMIN"); makeUser("tuser", "ROLE_USER")
        val (adminToken, _) = mintToken("tadmin")
        val (userToken, _) = mintToken("tuser")

        get(adminToken, "/api/tokens/all").then().statusCode(HttpStatus.OK.value())
        get(userToken, "/api/tokens/all").then().statusCode(HttpStatus.FORBIDDEN.value())
        get(userToken, "/api/tokens").then().statusCode(HttpStatus.OK.value()).body("$", hasSize<Any>(1))
    }

    @Test
    fun bearerPostNeedsNoCsrf_butTokenCannotMintTokens() {
        makeUser("tuser", "ROLE_USER")
        val (token, _) = mintToken("tuser")

        RestAssured.given().auth().none().header("Authorization", "Bearer $token")
            .contentType(ContentType.JSON).body("""{"name":"x"}""")
            .post("/api/tokens").then().statusCode(HttpStatus.FORBIDDEN.value())
    }

    @Test
    fun revokedTokenIs401() {
        makeUser("tuser", "ROLE_USER")
        val (token, id) = mintToken("tuser")
        get(token, "/api/tokens").then().statusCode(HttpStatus.OK.value())

        RestAssured.given().auth().preemptive().basic("tuser", PASSWORD)
            .delete("/api/tokens/$id").then().statusCode(HttpStatus.NO_CONTENT.value())

        get(token, "/api/tokens").then().statusCode(HttpStatus.UNAUTHORIZED.value())
    }

    @Test
    fun disabledUserAndDemotionStopTheToken() {
        val admin = makeUser("tadmin", "ROLE_ADMIN")
        val (token, _) = mintToken("tadmin")
        get(token, "/api/tokens/all").then().statusCode(HttpStatus.OK.value())

        roles.findAll().filter { it.springUser?.id == admin.id }.forEach { roles.delete(it) }
        get(token, "/api/tokens/all").then().statusCode(HttpStatus.FORBIDDEN.value())

        users.save(users.findById(admin.id!!).get().apply { enabled = false })
        get(token, "/api/tokens").then().statusCode(HttpStatus.UNAUTHORIZED.value())
    }

    @Test
    fun adminCanRevokeAnyonesToken_userCannot() {
        makeUser("tadmin", "ROLE_ADMIN"); makeUser("tuser", "ROLE_USER"); makeUser("other", "ROLE_USER")
        val (token, id) = mintToken("tuser")

        RestAssured.given().auth().preemptive().basic("other", PASSWORD)
            .delete("/api/tokens/$id").then().statusCode(HttpStatus.NOT_FOUND.value())
        RestAssured.given().auth().preemptive().basic("tadmin", PASSWORD)
            .delete("/api/tokens/$id").then().statusCode(HttpStatus.NO_CONTENT.value())
        get(token, "/api/tokens").then().statusCode(HttpStatus.UNAUTHORIZED.value())
    }

    @Test
    fun tokenPages_render_andShowSecretOnlyOnce() {
        makeUser("tadmin", "ROLE_ADMIN")
        val (secret, _) = mintToken("tadmin")
        val admin = RestAssured.given().auth().preemptive().basic("tadmin", PASSWORD).accept(ContentType.HTML)

        admin.get("/profile/tokens").then().statusCode(HttpStatus.OK.value())
            .body(org.hamcrest.Matchers.containsString("it-tadmin"))
            .body(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(secret)))
        RestAssured.given().auth().preemptive().basic("tadmin", PASSWORD).accept(ContentType.HTML)
            .get("/system/tokens").then().statusCode(HttpStatus.OK.value())
            .body(org.hamcrest.Matchers.containsString("tadmin"))
    }

    @Test
    fun bearerTokenCannotUseTokenPages_noTokenMinted_noSession() {
        makeUser("tuser", "ROLE_USER")
        val (token, id) = mintToken("tuser")
        val bearer = { RestAssured.given().auth().none().header("Authorization", "Bearer $token").accept(ContentType.HTML) }

        val post = bearer().formParam("name", "evil").post("/profile/tokens")
        post.then().statusCode(HttpStatus.FORBIDDEN.value())
        // Any session cookie (the app names it tempo-session-N) would be a Set-Cookie header.
        org.junit.jupiter.api.Assertions.assertNull(post.header("Set-Cookie"), "no session for a refused Bearer request")

        val list = bearer().get("/profile/tokens")
        list.then().statusCode(HttpStatus.FORBIDDEN.value())
        org.junit.jupiter.api.Assertions.assertNull(list.header("Set-Cookie"))
        val revoke = bearer().post("/profile/tokens/$id/revoke")
        revoke.then().statusCode(HttpStatus.FORBIDDEN.value())
        org.junit.jupiter.api.Assertions.assertNull(revoke.header("Set-Cookie"))

        // An ADMIN token is refused on the admin token pages too (the /system/** rule must not shadow it).
        makeUser("tadmin", "ROLE_ADMIN")
        val (adminToken, _) = mintToken("tadmin")
        RestAssured.given().auth().none().header("Authorization", "Bearer $adminToken")
            .get("/system/tokens").then().statusCode(HttpStatus.FORBIDDEN.value())

        // A signed-in non-admin still cannot open the admin token page.
        RestAssured.given().auth().preemptive().basic("tuser", PASSWORD)
            .get("/system/tokens").then().statusCode(HttpStatus.FORBIDDEN.value())

        // Still exactly one token (the one used), and it was not revoked.
        get(token, "/api/tokens").then().statusCode(HttpStatus.OK.value()).body("$", hasSize<Any>(1))
    }
}
