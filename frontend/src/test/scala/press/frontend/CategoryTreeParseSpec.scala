package press.frontend

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import ujson.*

final class CategoryTreeParseSpec extends AnyFunSuite, Matchers:

  private val subRoot = "01900000-0000-7000-8000-000000000100"
  private val sub1 = "01900000-0000-7000-8000-000000000001"
  private val sub2 = "01900000-0000-7000-8000-000000000002"
  private val sub3 = "01900000-0000-7000-8000-000000000003"
  private val catTech = "01900000-0000-7000-8000-000000000010"
  private val catNested = "01900000-0000-7000-8000-000000000011"
  private val catClosed = "01900000-0000-7000-8000-000000000020"
  private val catInner = "01900000-0000-7000-8000-000000000021"
  private val catMissing = "01900000-0000-7000-8000-000000000099"

  private def sub(id: String, title: String, url: String, unread: Int): Obj =
    Obj(
      "id" -> Str(id),
      "name" -> Str(title),
      "feedUrl" -> Str(url),
      "unread" -> Num(unread)
    )

  private def sampleTree: Obj =
    Obj(
      "id" -> Str("all"),
      "feeds" -> Arr(sub(subRoot, "Root feed", "https://root.io/a", 1)),
      "children" -> Arr(
        Obj(
          "id" -> Str(catTech),
          "name" -> Str("Tech"),
          "expanded" -> Bool(true),
          "feeds" -> Arr(sub(sub1, "Alpha blog", "https://alpha.dev/rss", 2)),
          "children" -> Arr(
            Obj(
              "id" -> Str(catNested),
              "name" -> Str("Nested"),
              "parentId" -> Str(catTech),
              "expanded" -> Bool(true),
              "feeds" -> Arr(sub(sub2, "Beta news", "https://beta.news/atom", 3)),
              "children" -> Arr()
            )
          )
        )
      )
    )

  test("subscriptionPaneLayout keeps root uncategorized feeds separate"):
    val (rootFeeds, _) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "")
    rootFeeds.map(_.id) shouldBe List(subRoot)

  test("subscriptionPaneLayout preserves nested category hierarchy"):
    val (_, cats) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "")
    cats should have length 1
    cats.head.id shouldBe catTech
    cats.head.name shouldBe "Tech"
    cats.head.feeds.map(_.id) shouldBe List(sub1)
    cats.head.children should have length 1
    cats.head.children.head.id shouldBe catNested
    cats.head.children.head.feeds.map(_.id) shouldBe List(sub2)

  test("subscriptionPaneLayout subtreeUnread sums nested feeds"):
    val (_, cats) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "")
    cats.head.subtreeUnread shouldBe (2 + 3)

  test("subscriptionPaneLayout search prunes categories with no matching feeds"):
    val (_, cats) = CategoryTreeParse.subscriptionPaneLayout(sampleTree, "beta")
    cats should have length 1
    cats.head.id shouldBe catTech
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
          "id" -> Str(catClosed),
          "name" -> Str("Closed"),
          "expanded" -> Bool(false),
          "feeds" -> Arr(),
          "children" -> Arr(
            Obj(
              "id" -> Str(catInner),
              "name" -> Str("Inner"),
              "expanded" -> Bool(false),
              "feeds" -> Arr(sub(sub3, "Hidden gem", "https://gem.test/feed", 0)),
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
    cats.head.children.head.feeds.map(_.id) shouldBe List(sub3)

  test("categorySubtreeIdSet includes folder and descendants"):
    CategoryTreeParse.categorySubtreeIdSet(sampleTree, catTech) shouldBe Set(catTech, catNested)
    CategoryTreeParse.categorySubtreeIdSet(sampleTree, catNested) shouldBe Set(catNested)
    CategoryTreeParse.categorySubtreeIdSet(sampleTree, catMissing) shouldBe Set.empty

  test("parentPickerOptions excludes subtree and keeps root"):
    val excl = CategoryTreeParse.categorySubtreeIdSet(sampleTree, catTech)
    val opts = CategoryTreeParse.parentPickerOptions(sampleTree, excl)
    opts.map(_._1) shouldBe List("")

  test("categoryParentIdForFolder reads parentId field"):
    CategoryTreeParse.categoryParentIdForFolder(sampleTree, catNested) shouldBe catTech
    CategoryTreeParse.categoryParentIdForFolder(sampleTree, catTech) shouldBe ""
