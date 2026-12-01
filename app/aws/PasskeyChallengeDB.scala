package aws

import aws.PasskeyChallengeDB.UserChallenge.toDynamoItem
import cats.implicits.catsSyntaxMonadError
import com.gu.googleauth.UserIdentity
import com.webauthn4j.data.client.challenge.{Challenge, DefaultChallenge}
import com.webauthn4j.util.Base64UrlUtil
import models.{JanusException, PasskeyFlow}
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.*

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Try}

object PasskeyChallengeDB {

  private[aws] val tableName = "PasskeyChallenges"

  private def key(user: UserIdentity, flow: PasskeyFlow) =
    Map(
      "username" -> AttributeValue.fromS(user.username),
      "flow" -> AttributeValue.fromS(flow.toString)
    )

  case class UserChallenge(
      user: UserIdentity,
      flow: PasskeyFlow,
      challenge: Challenge,
      // TTL can take up to 48 hours to take effect so this will be a fallback rather than something to rely on
      expiresAt: Instant = Instant.now().plusSeconds(60)
  )

  object UserChallenge {
    def toDynamoItem(
        userChallenge: UserChallenge
    ): Map[String, AttributeValue] = {
      Map(
        "username" -> AttributeValue.fromS(userChallenge.user.username),
        "flow" -> AttributeValue.fromS(userChallenge.flow.toString),
        "challenge" -> AttributeValue.fromS(
          Base64UrlUtil.encodeToString(userChallenge.challenge.getValue)
        ),
        "expiresAt" -> AttributeValue.fromN(
          userChallenge.expiresAt.getEpochSecond.toString
        )
      )
    }
  }

  def insert(
      userChallenge: UserChallenge
  )(using dynamoDB: DynamoDbClient): Try[Unit] =
    Try {
      val item = toDynamoItem(userChallenge)
      val request =
        PutItemRequest.builder().tableName(tableName).item(item.asJava).build()
      dynamoDB.putItem(request)
      ()
    }.adaptError(err =>
      JanusException.failedToCreateDbItem(userChallenge.user, tableName, err)
    )

  def loadChallenge(
      user: UserIdentity,
      flow: PasskeyFlow
  )(using dynamoDB: DynamoDbClient): Try[GetItemResponse] = {
    Try {
      val request =
        GetItemRequest
          .builder()
          .tableName(tableName)
          .key(key(user, flow).asJava)
          .build()
      dynamoDB.getItem(request)
    }.adaptError(err => JanusException.failedToLoadDbItem(user, tableName, err))
  }

  private[aws] def deleteAuthenticationChallenge(
      user: UserIdentity,
      verifiedChallenge: GetItemResponse,
      now: Instant
  ): Delete = {
    val item = verifiedChallenge.item()
    Delete
      .builder()
      .tableName(tableName)
      .key(key(user, PasskeyFlow.Authentication).asJava)
      .conditionExpression(
        "challenge = :challenge AND expiresAt = :expiry AND expiresAt > :now"
      )
      .expressionAttributeValues(
        Map(
          ":challenge" -> item.get("challenge"),
          ":expiry" -> item.get("expiresAt"),
          ":now" -> AttributeValue.fromN(now.getEpochSecond.toString)
        ).asJava
      )
      .build()
  }

  def extractChallenge(
      response: GetItemResponse,
      user: UserIdentity
  ): Try[Challenge] = {
    if (response.hasItem) {
      Try {
        val item = response.item()
        val challenge =
          Base64UrlUtil.decode(item.get("challenge").s().getBytes(UTF_8))
        new DefaultChallenge(challenge)
      }
    } else
      Failure(JanusException.missingItemInDb(user, tableName))
  }

  def delete(
      user: UserIdentity,
      flow: PasskeyFlow
  )(using dynamoDB: DynamoDbClient): Try[Unit] =
    Try {
      val request =
        DeleteItemRequest
          .builder()
          .tableName(tableName)
          .key(key(user, flow).asJava)
          .build()
      dynamoDB.deleteItem(request)
      ()
    }.adaptError(err =>
      JanusException.failedToDeleteDbItem(user, tableName, err)
    )
}
