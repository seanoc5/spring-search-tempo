package com.oconeco.spring_search_tempo.base.rest

import com.oconeco.spring_search_tempo.SpringSearchTempoApplication
import com.oconeco.spring_search_tempo.base.config.BaseIT
import com.oconeco.spring_search_tempo.base.repos.SpringRoleRepository
import io.restassured.RestAssured
import io.restassured.http.ContentType
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.test.context.jdbc.Sql

/**
 * Issue #196: a plain USER (basic auth) must not be able to change roles or role assignments
 * through the REST API or the web UI; an ADMIN can. Personal-access-token logins resolve to the
 * same authorities as basic auth, so the same filter-chain rule covers them.
 */
@SpringBootTest(
    classes = [SpringSearchTempoApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
)
class RoleAdminSecurityTest : BaseIT() {

    @Autowired
    lateinit var springRoleRepository: SpringRoleRepository

    @Autowired
    lateinit var springUserRepository: com.oconeco.spring_search_tempo.base.repos.SpringUserRepository

    private fun asUser() = RestAssured.given().auth().preemptive().basic(LOGIN, PASSWORD)
        .accept(ContentType.JSON).contentType(ContentType.JSON)

    private fun asAdmin() = RestAssured.given().auth().preemptive().basic("admin", PASSWORD)
        .accept(ContentType.JSON).contentType(ContentType.JSON)

    @Test
    @Sql(value = ["/data/springRoleData.sql", "/data/springAdminData.sql"])
    fun user_cannotCreateRole() {
        asUser().body(readResource("/requests/springRoleDTORequest.json"))
            .post("/api/springRoles").then().statusCode(HttpStatus.FORBIDDEN.value())
        Assertions.assertEquals(3, springRoleRepository.count())
    }

    @Test
    @Sql(value = ["/data/springRoleData.sql", "/data/springAdminData.sql"])
    fun user_cannotUpdateRole() {
        asUser().body(readResource("/requests/springRoleDTORequest.json"))
            .put("/api/springRoles/1700").then().statusCode(HttpStatus.FORBIDDEN.value())
        Assertions.assertNotEquals("Ullamcorper eget nulla facilisi etiam dignissim diam.",
            springRoleRepository.findById(1700).orElseThrow().label)
    }

    @Test
    @Sql(value = ["/data/springRoleData.sql", "/data/springAdminData.sql"])
    fun user_cannotDeleteRole() {
        asUser().delete("/api/springRoles/1700").then().statusCode(HttpStatus.FORBIDDEN.value())
        Assertions.assertEquals(3, springRoleRepository.count())
    }

    @Test
    @Sql(value = ["/data/springRoleData.sql", "/data/springAdminData.sql"])
    fun user_cannotAssignRoleThroughUserApi() {
        asUser().body(readResource("/requests/springUserDTORequest.json"))
            .put("/api/springUsers/1600").then().statusCode(HttpStatus.FORBIDDEN.value())
        asUser().body(readResource("/requests/springUserDTORequest.json"))
            .post("/api/springUsers").then().statusCode(HttpStatus.FORBIDDEN.value())
        asUser().delete("/api/springUsers/1601").then().statusCode(HttpStatus.FORBIDDEN.value())
        Assertions.assertEquals(3, springUserRepository.count())
    }

    @Test
    @Sql(value = ["/data/springRoleData.sql", "/data/springAdminData.sql"])
    fun user_cannotUseWebRoleAndUserPages() {
        // GET avoids the CSRF filter, so a 403 here is the authorization rule, not a missing token.
        asUser().get("/springRoles/add").then().statusCode(HttpStatus.FORBIDDEN.value())
        asUser().get("/springUsers/edit/1600").then().statusCode(HttpStatus.FORBIDDEN.value())
        asAdmin().get("/springRoles/add").then().statusCode(HttpStatus.OK.value())
    }

    @Test
    @Sql(value = ["/data/springRoleData.sql", "/data/springAdminData.sql"])
    fun user_canStillReadRoles() {
        asUser().get("/api/springRoles").then().statusCode(HttpStatus.OK.value())
    }

    @Test
    @Sql(value = ["/data/springRoleData.sql", "/data/springAdminData.sql"])
    fun admin_canCreateUpdateAndDeleteRole() {
        asAdmin().body(readResource("/requests/springRoleDTORequest.json"))
            .post("/api/springRoles").then().statusCode(HttpStatus.CREATED.value())
        asAdmin().body(readResource("/requests/springRoleDTORequest.json"))
            .put("/api/springRoles/1700").then().statusCode(HttpStatus.OK.value())
        asAdmin().delete("/api/springRoles/1701").then().statusCode(HttpStatus.NO_CONTENT.value())
    }
}
