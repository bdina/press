package press.backend.db

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

@RunWith(classOf[JUnitRunner])
final class DataSourceBuilderSpec extends AnyFunSuite, Matchers:

  test("tuneH2Url appends MVStore tuning options to raw H2 file URLs"):
    val raw = "jdbc:h2:/app/data/press"
    val tuned = DataSourceBuilder.tuneH2Url(raw)
    tuned should include("COMPRESS=DEFLATE")
    tuned should include("WRITE_DELAY=10000")
    tuned should include("TRACE_LEVEL_FILE=0")
    tuned should include("CACHE_SIZE=65536")
    tuned should startWith("jdbc:h2:/app/data/press;")

  test("tuneH2Url leaves in-memory H2 database URLs untouched"):
    val mem = "jdbc:h2:mem:test_db;DB_CLOSE_DELAY=-1"
    DataSourceBuilder.tuneH2Url(mem) shouldBe mem

  test("tuneH2Url leaves non-H2 database URLs untouched"):
    val pg = "jdbc:postgresql://localhost:5432/press"
    DataSourceBuilder.tuneH2Url(pg) shouldBe pg

  test("tuneH2Url preserves explicitly configured H2 parameters while adding missing ones"):
    val partial = "jdbc:h2:./data/press;COMPRESS=LZF;WRITE_DELAY=5000"
    val tuned = DataSourceBuilder.tuneH2Url(partial)
    tuned should include("COMPRESS=LZF")
    tuned should not include "COMPRESS=DEFLATE"
    tuned should include("WRITE_DELAY=5000")
    tuned should not include "WRITE_DELAY=10000"
    tuned should include("TRACE_LEVEL_FILE=0")
    tuned should include("CACHE_SIZE=65536")
