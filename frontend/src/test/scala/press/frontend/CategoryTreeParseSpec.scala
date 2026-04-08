package press.frontend

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import ujson.*

final class CategoryTreeParseSpec extends AnyFunSuite, Matchers:

  private def sub(id: Long, title: String, url: String, unread: Int): Obj =
    Obj(
      "id" -> Num(id.toDouble),
      "name" -> Str(title),
      "feedUrl" -> Str(url),
      "unread" -> Num(unread)
    )

  private def sampleTree: Obj =
    Obj(
      "id" -> Str("all"),
      "feeds" -> Arr(sub(100, "Root feed", "https://root.io/a", 1)),
      "children" -> Arr(
        Obj(
          "id" -> Str("10"),
          "name" -> Str("Tech"),
          "expanded" -> Bool(true),
          "feeds" -> Arr(sub(1, "Alpha blog", "https://alpha.dev/rss", 2)),
          "children" -> Arr(
            Obj(
              "id" -> Str("11"),
              "name" -> Str("Nested"),
              "parentId" -> Str("10"),
              "expanded" -> Bool(true),
              "feeds" -> Arr(sub(2, "Beta news", "https://beta.news/atom", 3)),
              "children" -> Arr()
            )
          )
        )
      )
    )

  test("subscriptionPaneLayout keeps root uncategorized feeds separate"):
    val (rootFeeds, _) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "")
    rootFeeds.map(_.id) shouldBe List(100L)

  test("subscriptionPaneLayout preserves nested category hierarchy"):
    val (_, cats) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "")
    cats should have length 1
    cats.head.id shouldBe 10L
    cats.head.name shouldBe "Tech"
    cats.head.feeds.map(_.id) shouldBe List(1L)
    cats.head.children should have length 1
    cats.head.children.head.id shouldBe 11L
    cats.head.children.head.feeds.map(_.id) shouldBe List(2L)

  test("subscriptionPaneLayout subtreeUnread sums nested feeds"):
    val (_, cats) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "")
    cats.head.subtreeUnread shouldBe (2 + 3)

  test("subscriptionPaneLayout search prunes categories with no matching feeds"):
    val (_, cats) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "beta")
    cats should have length 1
    cats.head.id shouldBe 10L
    cats.head.feeds shouldBe empty
    cats.head.children should have length 1
    cats.head.children.head.feeds.map(_.title) shouldBe List("Beta news")

  test("subscriptionPaneLayout search filters root feeds"):
    val (rootFeeds, _) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "root")
    rootFeeds.map(_.title) shouldBe List("Root feed")

  test("subscriptionPaneLayout forces displayExpanded when search is non-empty"):
    val tree = Obj(
      "id" -> Str("all"),
      "feeds" -> Arr(),
      "children" -> Arr(
        Obj(
          "id" -> Str("20"),
          "name" -> Str("Closed"),
          "expanded" -> Bool(false),
          "feeds" -> Arr(),
          "children" -> Arr(
            Obj(
              "id" -> Str("21"),
              "name" -> Str("Inner"),
              "expanded" -> Bool(false),
              "feeds" -> Arr(sub(3, "Hidden gem", "https://gem.test/feed", 0)),
              "children" -> Arr()
            )
          )
        )
      )
    )
    val (_, cats) = CategoryTreeParse.subscriptionPaneLayout(tree, "gem")
    cats should have length 1
    cats.head.serverExpanded shouldBe false
    cats.head.displayExpanded shouldBe true
    cats.head.children should have length 1
    cats.head.children.head.displayExpanded shouldBe true
    cats.head.children.head.feeds.map(_.id) shouldBe List(3L)

  test("categorySubtreeIdSet includes folder and descendants"):
    CategoryTreeParse.categorySubtreeIdSet(sampleTree, "10") shouldBe Set("10", "11")
    CategoryTreeParse.categorySubtreeIdSet(sampleTree, "11") shouldBe Set("11")
    CategoryTreeParse.categorySubtreeIdSet(sampleTree, "99") shouldBe Set.empty

  test("parentPickerOptions excludes subtree and keeps root"):
    val excl = CategoryTreeParse.categorySubtreeIdSet(sampleTree, "10")
    val opts = CategoryTreeParse.parentPickerOptions(sampleTree, excl)
    opts.map(_._1) shouldBe List("")

  test("categoryParentIdForFolder reads parentId field"):
    CategoryTreeParse.categoryParentIdForFolder(sampleTree, "11") shouldBe "10"
    CategoryTreeParse.categoryParentIdForFolder(sampleTree, "10") shouldBe ""
