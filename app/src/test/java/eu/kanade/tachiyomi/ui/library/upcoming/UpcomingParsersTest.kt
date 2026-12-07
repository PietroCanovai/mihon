package eu.kanade.tachiyomi.ui.library.upcoming

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Test

class UpcomingParsersTest {

    private fun rss(vararg items: Pair<String, String>): String {
        val body = items.joinToString("") { (title, html) ->
            "<item><title>$title</title><description>${html.escapeXml()}</description></item>"
        }
        return """<?xml version="1.0"?><rss><channel>$body</channel></rss>"""
    }

    private fun String.escapeXml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    @Test
    fun `reads issues from an HTML shipping list with a written date`() {
        val html = """
            <p><strong>Chuck’s New Comic Book Releases List for Wednesday, December 16, 2026</strong> #ComicList</p>
            <h4 style="border-bottom: 3px solid;">PUBLISHER</h4>
            TITLE, ISSUE NUMBER, PRICE IN U.S. DOLLARS ("AR" means "ask your retailer for the price")<br />
            <br />
            <h4 style="border-bottom: 3px solid;">ALIEN BOOKS</h4>
            <a href="https://amzn.to/4vhTOFF">Badducks Volume 2 GN</a>, $12.99<br />
            <a href="https://ebay.us/4XRInL">Zorro Annual #1 (2026)(Cover A Gianenrico Bonacorsi)</a>, $5.99 (find on eBay)<br />
            <a href="https://ebay.us/4XRInL">Zorro Annual #1 (2026)(Cover B Fico Ossio)</a>, $5.99 (find on eBay)<br />
            <br />
            <h4 style="border-bottom: 3px solid;">BAD IDEA</h4>
            <a href="https://ebay.us/V2Ei15">It Demands Sacrifice #1 (Of 4)(2nd Printing Cover A Adam Pollina Foil Variant)</a>, $9.99<br />
            <a href="https://ebay.us/hGdKFZ">Planet Death #3 (Of 4)(Cover A Tomas Giorello)</a>, $5.99 (find on eBay)<br />
            Star Wars|Marvel: Hope Assembles #2 Battle Lines, AR<br />
        """.trimIndent()

        val entries = ShippingListParser.parse(rss("Chuck’s Comic List forDecember 16, 2026 (2 Weeks Out)" to html))

        entries.map { "${it.publisher}|${it.seriesName}|${it.number}|${it.subtitle}" }.shouldContainExactly(
            "ALIEN BOOKS|Zorro Annual|1|null",
            "BAD IDEA|Planet Death|3|null",
            "BAD IDEA|Star Wars|Marvel: Hope Assembles|2|Battle Lines",
        )
        entries.first().date shouldBe LocalDate(2026, 12, 16)
        entries.first().link shouldBe "https://ebay.us/4XRInL"
        entries.first().coverArtist shouldBe "Gianenrico Bonacorsi"
    }

    @Test
    fun `reads issues from a CSV shipping list`() {
        val html = """
            <p>Chuck&#39;s New Comic Book Releases List for Wednesday, December 2, 2026</p>
            <pre>DATE,PUBLISHER,CODE,TITLE,PRICE
            12/02/26,ABLAZE PUBLISHING,0726AZ0592,Lycan #1 (Of 3)(Cover A Tim Bradstreet),$5.99
            12/02/26,ABLAZE PUBLISHING,0726AZ0593,Lycan #1 (Of 3)(Cover B Tim Bradstreet Full Art Variant),AR
            12/02/26,AIRSHIP,9798897654406,Magic Maker, How To Create Magic Light Novel Volume 3 SC,$15.99
            12/02/26,ARCHIE COMICS PUBLICATIONS,0826AC0629,Shaquille O&#39;Neal Presents Vengeance #1 (Of 5)(Cover A Ray Anthony Height),$4.99</pre>
        """.trimIndent()

        val entries = ShippingListParser.parse(
            rss("Chuck&#39;s New Comic Book Releases List for 12/02/2026 (CSV)" to html),
        )

        entries.map { "${it.date}|${it.publisher}|${it.seriesName}|${it.number}" }.shouldContainExactly(
            "2026-12-02|ABLAZE PUBLISHING|Lycan|1",
            "2026-12-02|ARCHIE COMICS PUBLICATIONS|Shaquille O'Neal Presents Vengeance|1",
        )
    }

    @Test
    fun `reads solicits with credits, synopsis and the covers that follow them`() {
        val html = """
            <p>DC Comics Official Full February 2027 Solicits. Find more with this handy dandy solicits tag.</p>
            <p><a href="https://x.i.optimole.com/w:auto/https://bleedingcool.com/wp-content/uploads/2026/11/catalog-01.jpg"><img src="data:image/svg+xml,x"></a></p>
            <h2>Absolute Batman #27</h2>
            <p>(W) Scott Snyder (A/C) Nick Dragotta<br>
            Variant covers by Dike Ruan, Gabriele Dell'Otto | Foil by Nick Dragotta | 1:25 by Al Gofa<br>
            After the incredible cliffhanger in issue #25, superstars Scott Snyder and Nick Dragotta pick up where we left off.<br>
            32 pages &bull; $4.99 &bull; On Sale February 10, 2027</p>
            <p><a href="https://x.i.optimole.com/w:auto/https://bleedingcool.com/wp-content/uploads/2026/11/ABSBAT-27-main.jpg"><img data-opt-src="https://x.i.optimole.com/w:auto/https://bleedingcool.com/wp-content/uploads/2026/11/ABSBAT-27-main.jpg" src="data:image/svg+xml,x"></a></p>
            <h2>Absolute Wonder Woman #29</h2>
            <p>(W) Kelly Thompson (A) Fabiana Mascolo<br>
            Cover by Hayden Sherman<br>
            Psycho has thought of nothing but Wonder Woman since she first appeared in the skies over Gateway City.<br>
            32 pages &bull; $4.99 &bull; On Sale February 24, 2027</p>
            <style>#gallery-2 { margin: auto; }</style>
        """.trimIndent()

        val solicits = SolicitParser.parse(html, articleUrl = "https://bleedingcool.com/a/")

        val batman = solicits.getValue(SolicitParser.issueKey("Absolute Batman", "27"))
        batman.writer shouldBe "Scott Snyder"
        batman.artist shouldBe "Nick Dragotta"
        batman.coverCredits.shouldContainExactly(
            CoverCredit("Nick Dragotta", isMain = true),
            CoverCredit("Dike Ruan", isMain = false),
            CoverCredit("Gabriele Dell'Otto", isMain = false),
            CoverCredit("Nick Dragotta", isMain = false, note = "Foil"),
            CoverCredit("Al Gofa", isMain = false, note = "1:25"),
        )
        batman.details shouldBe "32 pages • $4.99 • On Sale February 10, 2027"
        batman.synopsis shouldBe
            "After the incredible cliffhanger in issue #25, superstars Scott Snyder and Nick Dragotta " +
            "pick up where we left off."
        batman.covers.shouldContainExactly(
            SolicitCover(
                "https://bleedingcool.com/wp-content/uploads/2026/11/ABSBAT-27-main.jpg",
                true,
                "Nick Dragotta",
            ),
        )

        val wonderWoman = solicits.getValue(SolicitParser.issueKey("Absolute Wonder Woman", "29"))
        wonderWoman.artist shouldBe "Fabiana Mascolo"
        wonderWoman.coverCredits.shouldContainExactly(CoverCredit("Hayden Sherman", isMain = true))
        wonderWoman.covers shouldBe emptyList()
    }

    @Test
    fun `covers named after an issue are found on either side of its heading`() {
        val upload = "https://bleedingcool.com/wp-content/uploads/2026/09"
        val html = """
            <p><img src="$upload/Catwoman-94-Main-Hardman-674x1024-1.jpg"></p>
            <h2>Catwoman #94</h2>
            <p>(W) Someone</p>
            <p><img src="$upload/Batgirl-26-Main-Talaski-675x1024-1.jpg"></p>
            <h2>Batgirl #26</h2>
            <p>(W) Someone</p>
            <p><img src="$upload/Nightwing-145-OTO-1-Rossmo-674x1024-1.jpg"><img src="$upload/Nightwing-145-Main-Fornes.jpg"></p>
            <h2>Nightwing #145</h2>
            <p>(W) Someone</p>
            <p><img src="$upload/Batman-160-Main.jpg"></p>
            <h2>Batman #1</h2>
        """.trimIndent()

        val solicits = SolicitParser.parse(html, null)

        solicits.getValue(SolicitParser.issueKey("Batgirl", "26")).covers.map { it.url }
            .shouldContainExactly("$upload/Batgirl-26-Main-Talaski-675x1024-1.jpg")
        solicits.getValue(SolicitParser.issueKey("Nightwing", "145")).covers.map { it.url }.shouldContainExactly(
            "$upload/Nightwing-145-Main-Fornes.jpg",
            "$upload/Nightwing-145-OTO-1-Rossmo-674x1024-1.jpg",
        )
        solicits.getValue(SolicitParser.issueKey("Batman", "1")).covers shouldBe emptyList()
    }

    @Test
    fun `an unnumbered book ends the issue before it`() {
        val html = """
            <h2>Roam #1</h2>
            <p>(W) Brian K. Vaughan (A/C) Cliff Chiang<br>
            56 pages &bull; $4.99 &bull; On Sale February 24, 2027</p>
            <h2>Content OGN</h2>
            <p>(W) Curt Pires (A/C) Ryan Quackenbush<br>
            144 pages &bull; $16.99 &bull; On Sale February 24, 2027</p>
        """.trimIndent()

        val roam = SolicitParser.parse(html, null).getValue(SolicitParser.issueKey("Roam", "1"))

        roam.writer shouldBe "Brian K. Vaughan"
        roam.details shouldBe "56 pages • $4.99 • On Sale February 24, 2027"
    }

    @Test
    fun `details at the end of a synopsis are split off`() {
        val html = "<h2>Batgirl #26</h2><p>(W) Tate Brombal (A) Stephen Segovia<br>" +
            "Daddy dearest. David Cain is back in Gotham. 32 pgs &bull; $3.99, On Sale December 2, 2026</p>"

        val solicit = SolicitParser.parse(html, null).getValue(SolicitParser.issueKey("Batgirl", "26"))

        solicit.synopsis shouldBe "Daddy dearest. David Cain is back in Gotham."
        solicit.details shouldBe "32 pgs • $3.99, On Sale December 2, 2026"
    }

    @Test
    fun `a cover credit stops at the variant list`() {
        val html = "<h2>Midnight X-Men #5</h2><p>(W) Jonathan Hickman (A) Matteo Buffagni (C) Dike Ruan | " +
            "Cover B by Marcelo Ferreira (Midnight Bloodbath Variant)</p>"

        val solicit = SolicitParser.parse(html, null).getValue(SolicitParser.issueKey("Midnight X-Men", "5"))

        solicit.coverCredits.shouldContainExactly(
            CoverCredit("Dike Ruan", isMain = true),
            CoverCredit("Marcelo Ferreira", isMain = false, note = "Midnight Bloodbath"),
        )
    }

    @Test
    fun `a list of covers starts with the main one and labels the images by artist`() {
        val upload = "https://bleedingcool.com/wp-content/uploads/2026/09"
        val html = """
            <h2>Teen Titans #4</h2>
            <p>(W) Someone (A) Someone Else<br>
            Covers: Daniele Di Nicuolo, Javi Fern&aacute;ndez, Chrissie Zullo-Uminga, Eddy Barrows<br>
            The Titans are back. 32 pgs &bull; $3.99, On Sale December 9, 2026</p>
            <p><img src="$upload/Teen-Titans-4-OTO-Zullo-Uminga-675x1024-1.jpg">
            <img src="$upload/Teen-Titans-4-OTO-Barrows-669x1024-1.jpg">
            <img src="$upload/Teen-Titans-4-Fernandez-Variant-674x1024-1.jpg">
            <img src="$upload/Teen-Titans-4-Main-675x1024-1.jpg"></p>
        """.trimIndent()

        val solicit = SolicitParser.parse(html, null).getValue(SolicitParser.issueKey("Teen Titans", "4"))

        solicit.coverCredits.map { "${it.artist}|${it.isMain}" }.shouldContainExactly(
            "Daniele Di Nicuolo|true",
            "Javi Fernández|false",
            "Chrissie Zullo-Uminga|false",
            "Eddy Barrows|false",
        )
        solicit.synopsis shouldBe "The Titans are back."
        solicit.covers.map { "${it.url.substringAfterLast('/')}|${it.isMain}|${it.artist}" }.shouldContainExactly(
            "Teen-Titans-4-Main-675x1024-1.jpg|true|Daniele Di Nicuolo",
            "Teen-Titans-4-OTO-Zullo-Uminga-675x1024-1.jpg|false|Chrissie Zullo-Uminga",
            "Teen-Titans-4-OTO-Barrows-669x1024-1.jpg|false|Eddy Barrows",
            "Teen-Titans-4-Fernandez-Variant-674x1024-1.jpg|false|Javi Fernández",
        )
    }

    @Test
    fun `one credit can name the writer, artist and cover artist`() {
        val html = "<h2>Wolverine: Paradise #3 (of 5)</h2><p>(W/A/C) Dan Panosian<br>" +
            "Variant Cover by J. Scott Campbell<br>Variant Cover by Minkyu Jung (1:25)</p>"

        val solicit = SolicitParser.parse(html, null).getValue(SolicitParser.issueKey("Wolverine: Paradise", "3"))

        solicit.writer shouldBe "Dan Panosian"
        solicit.artist shouldBe "Dan Panosian"
        solicit.coverCredits.shouldContainExactly(
            CoverCredit("Dan Panosian", isMain = true),
            CoverCredit("J. Scott Campbell", isMain = false),
            CoverCredit("Minkyu Jung", isMain = false, note = "1:25"),
        )
    }

    @Test
    fun `labeled covers say which is the main one`() {
        val html = "<h2>Power Rangers #5</h2><p>(W) Someone<br>Covers: Tony Harris (Variant), " +
            "Gustaffo Vargas (Main), Chris Mooneyham (Connecting Cardstock Variant), TBA (Incentive), " +
            "N/A (Blank Sketch Variant)</p>"

        val solicit = SolicitParser.parse(html, null).getValue(SolicitParser.issueKey("Power Rangers", "5"))

        solicit.coverCredits.shouldContainExactly(
            CoverCredit("Tony Harris", isMain = false),
            CoverCredit("Gustaffo Vargas", isMain = true),
            CoverCredit("Chris Mooneyham", isMain = false, note = "Connecting Cardstock"),
            CoverCredit("TBA", isMain = false, note = "Incentive"),
        )
    }

    @Test
    fun `lettered and variant cover lines credit every cover`() {
        val upload = "https://bleedingcool.com/wp-content/uploads/2026/09"
        val html = """
            <h2>Avengers #2</h2>
            <p>(W) Chip Zdarsky (A/C) Marco Checchetto<br>
            Variant Cover by Jonas Scharf<br>
            Color Block Black Virgin Variant Cover by David Nakayama (1:50)</p>
            <p><img src="$upload/AVEN2026002-JonasScharfVar.jpg"><img src="$upload/AVEN2026002-Cover.jpg"></p>
            <h2>Mad X-Men #1</h2>
            <p>Cover A by Tony S. Daniel<br>
            Cover B by Simone Di Meo (Character)<br>
            Cover G by David Nakayama (Virgin Color Block Black, 1:50)</p>
            <p><img src="$upload/MAXXMEN2026001-cvr-b.jpg"><img src="$upload/MAXXMEN2026001-cov.jpg"></p>
        """.trimIndent()

        val solicits = SolicitParser.parse(html, null)

        val avengers = solicits.getValue(SolicitParser.issueKey("Avengers", "2"))
        avengers.artist shouldBe "Marco Checchetto"
        avengers.coverCredits.shouldContainExactly(
            CoverCredit("Marco Checchetto", isMain = true),
            CoverCredit("Jonas Scharf", isMain = false),
            CoverCredit("David Nakayama", isMain = false, note = "Color Block Black Virgin, 1:50"),
        )
        avengers.covers.map { "${it.url.substringAfterLast('/')}|${it.isMain}|${it.artist}" }.shouldContainExactly(
            "AVEN2026002-Cover.jpg|true|Marco Checchetto",
            "AVEN2026002-JonasScharfVar.jpg|false|Jonas Scharf",
        )

        val xMen = solicits.getValue(SolicitParser.issueKey("Mad X-Men", "1"))
        xMen.coverCredits.shouldContainExactly(
            CoverCredit("Tony S. Daniel", isMain = true),
            CoverCredit("Simone Di Meo", isMain = false, note = "Character"),
            CoverCredit("David Nakayama", isMain = false, note = "Virgin Color Block Black, 1:50"),
        )
        xMen.covers.map { it.isMain }.shouldContainExactly(true, false)
        xMen.synopsis shouldBe null
    }

    @Test
    fun `reads older articles that put each issue in one paragraph after its covers`() {
        val upload = "https://bleedingcool.com/wp-content/uploads/2025/12"
        fun gallery(vararg files: String) = files.joinToString("", "<div class=\"gallery\">", "</div>") {
            "<dl class=\"gallery-item\"><dt><a href=\"https://mlpnk72yciwc.i.optimole.com/cqhiHLc.IIZS~2ef73/" +
                "w:auto/h:auto/q:75/$upload/$it\"><img src=\"data:image/svg+xml,%3Csvg\"></a></dt></dl>"
        }
        val html = """
            ${gallery(
            "imgi_386_Batgirl-17-main-scaled-1.jpeg",
            "imgi_395_Batgirl-17-womens-history-month.jpeg",
            "imgi_404_Batgirl-17-Kyuyong-scaled-1.jpeg",
        )}
            <p>BATGIRL #17<br>
            Writer(s): TATE BROMBAL<br>
            Artist(s): TAKESHI MIYAZAWA<br>
            Cover Artist(s): DAVID TALASKI<br>
            Variant Covers:<br>
            Variant cover by KYUYONG EOM<br>
            Corner Box variant by JORGE JIMENEZ<br>
            Women's History Month variant cover by LEIRIX<br>
            Symbol variant cover<br>
            ${'$'}3.99 US | 32 pages | Variant ${'$'}4.99 US (card stock)<br>
            On Sale: 3/4/26<br>
            Spinning directly out of the events of DC K.O., Batgirl is back in Gotham City.</p>
            ${gallery("imgi_410_Catwoman-85-main.jpeg")}
            <p>CATWOMAN #85<br>
            Writer(s): TORUNN GRONBEKK<br>
            Artist(s): DAVIDE GIANFELICE<br>
            Cover Artist(s): SEBA FIUMARA<br>
            Variant covers by FRANK CHO, MAHMUD ASRAR, and W. SCOTT FORBES<br>
            On Sale: 3/18/26<br>
            Selina Kyle's blood-soaked international tour has come to an end!</p>
        """.trimIndent()

        val solicits = SolicitParser.parse(html, articleUrl = null)

        val batgirl = solicits.getValue(SolicitParser.issueKey("Batgirl", "17"))
        batgirl.writer shouldBe "Tate Brombal"
        batgirl.artist shouldBe "Takeshi Miyazawa"
        batgirl.coverCredits.shouldContainExactly(
            CoverCredit("David Talaski", isMain = true),
            CoverCredit("Kyuyong Eom", isMain = false),
            CoverCredit("Jorge Jimenez", isMain = false, note = "Corner Box"),
            CoverCredit("Leirix", isMain = false, note = "Women's History Month"),
        )
        batgirl.details shouldBe "\$3.99 US | 32 pages | Variant \$4.99 US (card stock) • On Sale: 3/4/26"
        batgirl.synopsis shouldBe "Spinning directly out of the events of DC K.O., Batgirl is back in Gotham City."
        batgirl.covers.map { "${it.url.substringAfterLast('/')}|${it.isMain}|${it.artist}" }.shouldContainExactly(
            "imgi_386_Batgirl-17-main-scaled-1.jpeg|true|David Talaski",
            "imgi_395_Batgirl-17-womens-history-month.jpeg|false|Leirix",
            "imgi_404_Batgirl-17-Kyuyong-scaled-1.jpeg|false|Kyuyong Eom",
        )

        val catwoman = solicits.getValue(SolicitParser.issueKey("Catwoman", "85"))
        catwoman.coverCredits.map { it.artist }.shouldContainExactly(
            "Seba Fiumara",
            "Frank Cho",
            "Mahmud Asrar",
            "W. Scott Forbes",
        )
        catwoman.covers.single().isMain shouldBe true
    }

    @Test
    fun `reads bylines after a bold title in the same paragraph`() {
        val html = """
            <p><b>Batgirl #12</b><br>
            Written by TATE BROMBAL<br>
            Art by TAKESHI MIYAZAWA<br>
            Cover by DAVID TALASKI<br>
            Variant cover by RIAN GONZALES<br>
            ${'$'}3.99 US | 32 pages | Variant ${'$'}4.99 US (card stock)<br>
            An unexpected call from the Bat-Family brings Cass up to speed.</p>
            <p><b>Batman and Robin: Year One #12</b><br>
            Written by MARK WAID and CHRIS SAMNEE<br>
            Art and cover by CHRIS SAMNEE<br>
            Variant covers by JAMAL CAMPBELL, RYAN SOOK, JOE QUINONES</p>
        """.trimIndent()

        val solicits = SolicitParser.parse(html, articleUrl = null)

        val batgirl = solicits.getValue(SolicitParser.issueKey("Batgirl", "12"))
        batgirl.writer shouldBe "Tate Brombal"
        batgirl.artist shouldBe "Takeshi Miyazawa"
        batgirl.coverCredits.shouldContainExactly(
            CoverCredit("David Talaski", isMain = true),
            CoverCredit("Rian Gonzales", isMain = false),
        )
        batgirl.synopsis shouldBe "An unexpected call from the Bat-Family brings Cass up to speed."
        val batman = solicits.getValue(SolicitParser.issueKey("Batman and Robin: Year One", "12"))
        batman.writer shouldBe "Mark Waid and Chris Samnee"
        batman.artist shouldBe "Chris Samnee"
        batman.coverCredits.map { it.artist }.shouldContainExactly(
            "Chris Samnee",
            "Jamal Campbell",
            "Ryan Sook",
            "Joe Quinones",
        )
    }

    @Test
    fun `credit labels can drop the plural and catalog pages are no covers where others are named`() {
        val upload = "https://bleedingcool.com/wp-content/uploads/2025/10"
        val html = """
            <p>BATGIRL #15<br>
            Writer: TATE BROMBAL<br>
            Cover Artist: REIKO MURAKAMI<br>
            On Sale: 1/7/26<br>
            Batgirl's journey toward vengeance reaches its peak.</p>
            <p><a href="$upload/21.jpg"><img src="$upload/21.jpg"></a></p>
            <p><a href="$upload/dc_connect_63-22.jpg"><img src="$upload/dc_connect_63-22.jpg"></a></p>
            <p><a href="$upload/Catwoman-82-main.jpg"><img src="$upload/Catwoman-82-main.jpg"></a></p>
            <p>CATWOMAN #82<br>
            Writer: TORUNN GRONBEKK<br>
            On Sale: 1/21/26</p>
        """.trimIndent()

        val solicits = SolicitParser.parse(html, articleUrl = null)

        val batgirl = solicits.getValue(SolicitParser.issueKey("Batgirl", "15"))
        batgirl.writer shouldBe "Tate Brombal"
        batgirl.coverCredits.shouldContainExactly(CoverCredit("Reiko Murakami", isMain = true))
        batgirl.covers shouldBe emptyList()
        val catwoman = solicits.getValue(SolicitParser.issueKey("Catwoman", "82"))
        catwoman.covers.map { it.url.substringAfterLast('/') }.shouldContainExactly("Catwoman-82-main.jpg")
    }

    @Test
    fun `solicit headings match shipping list spellings`() {
        val solicits = SolicitParser.parse("<h2>Star Wars|Marvel: Hope Assembles #2 (of 6)</h2><p>Text</p>", null)
        solicits shouldContainKey SolicitParser.issueKey("Star Wars Marvel Hope Assembles", "02")
    }

    @Test
    fun `titles normalize across sites`() {
        Titles.normalize("Absolute Batman (2024-)") shouldBe "absolute batman"
        Titles.normalize("The Amazing Spider-Man") shouldBe "amazing spider man"
        Titles.normalize("Rock & Roll") shouldBe Titles.normalize("Rock and Roll")
        Titles.normalize("Pokémon Adventures") shouldBe "pokemon adventures"
        Titles.similarity("one piece", "one piece") shouldBe 1.0
        Titles.similarity("kagurabachi", "kagura bachi") shouldBeGreaterThan 0.85
        Titles.similarity("one piece", "one punch man") shouldBeLessThan 0.85
    }
}
