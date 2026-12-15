/*
 * Copyright 2022 CozyDev
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package pink.cozydev.protosearch.laika

import pink.cozydev.protosearch.MultiIndex

import cats.effect.IO
import laika.api.Transformer
import laika.api.config.ConfigBuilder
import laika.ast.Path
import laika.config.SyntaxHighlighting
import laika.format.Markdown
import laika.ast.{Document, Paragraph, Path, RootElement, Text}
import laika.config.SyntaxHighlighting
import laika.format.Markdown
import laika.io.model.{InputTree, InputTreeBuilder}
import laika.io.syntax.*
import munit.CatsEffectSuite
import scodec.bits.ByteVector

class IndexFormatSuite extends CatsEffectSuite {

  val dir: Path = Path.Root / "client"

  def renderIndex(tree: InputTreeBuilder[IO], configKeys: List[String] = Nil): IO[MultiIndex] = {
    val transformer = Transformer
      .from(Markdown)
      .to(IndexFormat.withConfigKeys(configKeys))
      .using(Markdown.GitHubFlavor, SyntaxHighlighting)
      .parallel[IO]
      .build
    fs2.io
      .readOutputStream[IO](1024)(out =>
        transformer.use(_.fromInput(tree).toStream(IO(out)).transform)
      )
      .compile
      .toVector
      .map(bs => MultiIndex.codec.decodeValue(ByteVector(bs).toBitVector))
      .map(i => i.require)
  }

  def renderIndexWithDocs(docs: List[(Path, String)], format: IndexFormat): IO[MultiIndex] = {
    val tree = docs.foldLeft(InputTree[IO]) { case (t, (path, content)) =>
      t.addString(content, path)
    }
    renderIndexWithTree(tree, format)
  }

  def renderIndexWithTree(tree: InputTreeBuilder[IO], format: IndexFormat): IO[MultiIndex] = {
    val transformer = Transformer
      .from(Markdown)
      .to(format)
      .using(Markdown.GitHubFlavor, SyntaxHighlighting)
      .parallel[IO]
      .build
    val bytes = fs2.io
      .readOutputStream[IO](1024)(out =>
        transformer.use(_.fromInput(tree).toStream(IO(out)).transform)
      )
      .compile
      .toVector
    val index = bytes.map(bs => MultiIndex.codec.decodeValue(ByteVector(bs).toBitVector))
    index.map(i => i.require)
  }

  test("stores body field") {
    val doc =
      """|# The Title
         |normal **bold** *italics* `code`
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val body = renderIndex(tree).map(idx => idx.fields.get("body").map(_.toList))
    assertIO(body, Some(List("The Title\nnormal bold italics code\n")))
  }

  test("stores title field") {
    val doc =
      """|# The Title
         |normal **bold** *italics* `code`
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val title = renderIndex(tree).map(idx => idx.fields.get("title").map(_.toList))
    assertIO(title, Some(List("The Title")))
  }

  test("stores title field with extracted text") {
    val doc =
      """|# The Title `hasSpan`
         |normal **bold** *italics* `code`
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val title = renderIndex(tree).map(idx => idx.fields.get("title").map(_.toList))
    assertIO(title, Some(List("The Title hasSpan")))
  }

  test("stores path field without .txt suffix") {
    val doc =
      """|# The Title
         |normal **bold** *italics* `code`
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val path =
      renderIndex(tree).map(idx => idx.fields.get("path").map(_.toList))
    assertIO(path, Some(List("client/doc")))
  }

  val docs: List[(Path, String)] = List(
    (Path.Root / "one.md", "# Doc 1\n one."),
    (Path.Root / "two.md", "# Doc 2\n two.")
  )
  test("IndexFormat.exclude(Nil) includes all docs") {
    val format = IndexFormat(Nil)
    val index = renderIndexWithDocs(docs, format)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("one", "two")))
  }

  test("IndexFormat.exclude excludes matching docs") {
    val format = IndexFormat(List(Path.Root / "one.md"))
    val index = renderIndexWithDocs(docs, format)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("two")))
  }

  test("IndexFormat.exclude excludes without needing the suffix") {
    val format = IndexFormat(List(Path.Root / "one"))
    val index = renderIndexWithDocs(docs, format)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("two")))
  }

  test("IndexFormat.exclude with no matching path includes all docs") {
    val format = IndexFormat(List(Path.Root / "doesnt-exist.md"))
    val index = renderIndexWithDocs(docs, format)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("one", "two")))
  }

  val docsAndCats: List[(Path, String)] = List(
    (Path.Root / "one.md", "# Doc 1\n one."),
    (Path.Root / "two.md", "# Doc 2\n two."),
    (Path.Root / "cats" / "ziggy.md", "# Ziggy\n a good boy."),
    (Path.Root / "cats" / "neeko.md", "# Neeko\n also a good boy.")
  )
  test("IndexFormat.exclude can exclude directories") {
    val format = IndexFormat(List(Path.Root / "cats"))
    val index = renderIndexWithDocs(docsAndCats, format)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("one", "two")))
  }

  test("config keys: indexes string value") {
    val doc =
      """|{%
         |  author: "Jane Doe"
         |%}
         |# The Title
         |Some content.
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val index = renderIndex(tree, configKeys = List("author"))
    val author = index.map(_.fields.get("author").map(_.toList))
    assertIO(author, Some(List("Jane Doe")))
  }

  test("config keys: indexes array values joined with spaces") {
    val doc =
      """|{%
         |  tags: [summits, events]
         |%}
         |# The Title
         |Some content.
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val index = renderIndex(tree, configKeys = List("tags"))
    val tags = index.map(_.fields.get("tags").map(_.toList))
    assertIO(tags, Some(List("summits events")))
  }

  test("config keys: missing key returns empty string") {
    val doc =
      """|# The Title
         |Some content.
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val index = renderIndex(tree, configKeys = List("author"))
    val author = index.map(_.fields.get("author").map(_.toList))
    assertIO(author, Some(List("")))
  }

  test("config keys: multiple documents with and without key") {
    val doc1 =
      """|{%
         |  author: "Jane Doe"
         |%}
         |# First
         |Content one.
         |""".stripMargin
    val doc2 =
      """|# Second
         |Content two.
         |""".stripMargin
    val tree = InputTree[IO]
      .addString(doc1, dir / "doc1.md")
      .addString(doc2, dir / "doc2.md")
    val index = renderIndex(tree, configKeys = List("author"))
    val author = index.map(_.fields.get("author").map(_.toList))
    assertIO(author, Some(List("Jane Doe", "")))
  }

  test("config keys: substitution variables resolved from directory config") {
    val doc =
      """|{%
         |  author: [${armanbilge}, ${valencik}]
         |%}
         |# The Title
         |Some content.
         |""".stripMargin
    val dirConfig = ConfigBuilder.empty
      .withValue("armanbilge", "Arman Bilge")
      .withValue("valencik", "Andrew Valencik")
      .build
    val tree = InputTree[IO]
      .addString(doc, dir / "doc.md")
      .addConfig(dirConfig, dir)
    val index = renderIndex(tree, configKeys = List("author"))
    val author = index.map(_.fields.get("author").map(_.toList))
    assertIO(author, Some(List("Arman Bilge Andrew Valencik")))
  }

  test("config keys: empty list adds no extra fields") {
    val doc =
      """|{%
         |  author: "Jane Doe"
         |%}
         |# The Title
         |Some content.
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val idx = renderIndex(tree, configKeys = Nil)
    val hasAuthor = idx.map(_.fields.contains("author"))
    assertIO(hasAuthor, false)
  }

  test("config keys: boolean and numeric values indexed as strings") {
    val doc =
      """|{%
         |  featured: true
         |  year: 2024
         |%}
         |# The Title
         |Some content.
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val index = renderIndex(tree, configKeys = List("featured", "year"))
    val featured = index.map(_.fields.get("featured").map(_.toList))
    val year = index.map(_.fields.get("year").map(_.toList))
    assertIO(featured, Some(List("true")))
    assertIO(year, Some(List("2024")))
  }

  test("config keys: dot-path notation indexes nested ObjectValue fields") {
    val doc =
      """|{%
         |  metadata: {
         |    author: "Jane Doe"
         |    section: "Blog"
         |  }
         |%}
         |# The Title
         |Some content.
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val index = renderIndex(tree, configKeys = List("metadata.author", "metadata.section"))
    val author = index.map(_.fields.get("metadata.author").map(_.toList))
    val section = index.map(_.fields.get("metadata.section").map(_.toList))
    assertIO(author, Some(List("Jane Doe")))
    assertIO(section, Some(List("Blog")))
  }

  test("config keys: ObjectValue at key returns empty string") {
    val doc =
      """|{%
         |  metadata: {
         |    author: "Jane Doe"
         |    section: "Blog"
         |  }
         |%}
         |# The Title
         |Some content.
         |""".stripMargin
    val tree = InputTree[IO].addString(doc, dir / "doc.md")
    val index = renderIndex(tree, configKeys = List("metadata"))
    val metadataObj = index.map(_.fields.get("metadata").map(_.toList))
    assertIO(metadataObj, Some(List("")))
  }

  test("protosearch.exclude config excludes a document") {
    val docs = List(
      (Path.Root / "one.md", "{% protosearch.exclude = true %}\n# Doc 1\n one."),
      (Path.Root / "two.md", "# Doc 2\n two.")
    )
    val index = renderIndexWithDocs(docs, IndexFormat.default)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("two")))
  }

  test("protosearch.exclude config in directory.conf excludes a directory") {
    val docs = List(
      (Path.Root / "one.md", "# Doc 1\n one."),
      (Path.Root / "cats" / "directory.conf", "protosearch.exclude = true"),
      (Path.Root / "cats" / "ziggy.md", "# Ziggy\n a good boy."),
      (Path.Root / "cats" / "kittens" / "neeko.md", "# Neeko\n also a good boy.")
    )
    val index = renderIndexWithDocs(docs, IndexFormat.default)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("one")))
  }

  test("protosearch.exclude config can be added programmatically to a document") {
    val excludedDoc = Document(
      Path.Root / "one.md",
      RootElement(Seq(Paragraph(Seq(Text("one.")))))
    ).modifyConfig(_.withValue("protosearch.exclude", true))
    val tree = InputTree[IO]
      .addDocument(excludedDoc)
      .addString("# Doc 2\n two.", Path.Root / "two.md")
    val index = renderIndexWithTree(tree, IndexFormat.default)
    val indexedPaths = index.map(idx => idx.fields.get("path").map(_.toList))
    assertIO(indexedPaths, Some(List("two")))
  }

}
