package aws

import aws.PasskeyChallengeDB.*
import com.gu.googleauth.UserIdentity
import com.webauthn4j.data.client.challenge.DefaultChallenge
import models.PasskeyFlow.Registration
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.KeyType.{HASH, RANGE}
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType.S
import software.amazon.awssdk.services.dynamodb.model.*

import java.nio.charset.StandardCharsets.UTF_8
import java.time.ZoneOffset.UTC
import java.time.{Clock, Instant}
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success}

/** Integration tests of PasskeyChallengeDB.
  *
  * These tests require a local Dynamo DB service to be available. See
  * [[./local-dev/README.md#setting-up-passkeys-tables Setting up Passkeys tables]]
  */
class PasskeyChallengeDBTest extends AnyFreeSpec with Matchers {

  "extractChallenge" - {
    val user =
      UserIdentity("", "test.user@example.com", "Test", "User", 0, None)
    val challenge = new DefaultChallenge("challenge".getBytes(UTF_8))
    val now = Instant.parse("2026-12-01T01:00:00Z")
    val clock = Clock.fixed(now, UTC)

    def responseWithExpiry(expiresAt: Instant): GetItemResponse =
      GetItemResponse
        .builder()
        .item(
          UserChallenge
            .toDynamoItem(
              UserChallenge(user, Registration, challenge, expiresAt)
            )
            .asJava
        )
        .build()

    "returns an unexpired challenge" in {
      extractChallenge(
        responseWithExpiry(now.plusSeconds(1)),
        user,
        clock
      ).get.getValue shouldBe challenge.getValue
    }

    "rejects an expired challenge still present in the table" in {
      extractChallenge(
        responseWithExpiry(now.minusSeconds(1)),
        user,
        clock
      ).isFailure shouldBe true
    }

    "rejects a challenge at its expiry deadline" in {
      extractChallenge(
        responseWithExpiry(now),
        user,
        clock
      ).isFailure shouldBe true
    }

    "rejects a challenge with missing or invalid expiry metadata" in {
      val item =
        responseWithExpiry(now.plusSeconds(60)).item().asScala.toMap
      val invalidItems = Seq(
        item - "expiresAt",
        item.updated("expiresAt", AttributeValue.fromS("not a number")),
        item.updated("expiresAt", AttributeValue.fromN("1.5"))
      )

      invalidItems.foreach { invalidItem =>
        val response =
          GetItemResponse.builder().item(invalidItem.asJava).build()
        extractChallenge(response, user, clock).isFailure shouldBe true
      }
    }
  }

  "test db stuff - use this to test DynamoDB stuff locally during development" - {
    given dynamoDB: DynamoDbClient = Clients.localDb

    "insertion and querying" - {
      val userChallenge = UserChallenge(
        UserIdentity(
          sub = "",
          email = "test.user@example.com",
          firstName = "Test",
          lastName = "User",
          exp = 0,
          avatarUrl = None
        ),
        Registration,
        new DefaultChallenge("challenge".getBytes(UTF_8))
      )

      "insertion succeeds" ignore {
        insert(userChallenge) match {
          case Failure(e) =>
            fail(s"Failed to insert user challenge: ${e.getMessage}")
          case Success(_) => succeed
        }
      }

      "load succeeds" ignore {
        (for {
          response <- loadChallenge(userChallenge.user, userChallenge.flow)
          challenge <- extractChallenge(response, userChallenge.user)
        } yield challenge) match {
          case Failure(e) =>
            fail(s"Failed to load user challenge: ${e.getMessage}")
          case Success(challenge) =>
            challenge.getValue shouldBe userChallenge.challenge.getValue
        }
      }

      "deletion succeeds" ignore {
        delete(userChallenge.user, Registration) match {
          case Failure(e) =>
            fail(s"Failed to delete user challenge: ${e.getMessage}")
          case Success(_) => succeed
        }
      }
    }

  }
}
