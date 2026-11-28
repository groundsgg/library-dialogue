package gg.grounds.dialogue.json

import gg.grounds.dialogue.core.validation.ContentFingerprint
import gg.grounds.dialogue.core.validation.ContentPin
import gg.grounds.dialogue.core.validation.ValidatedDialogue
import gg.grounds.dialogue.core.validation.ValidationReport.Problem
import gg.grounds.dialogue.core.validation.ValidationReport.Severity
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Atomically installs an entirely valid catalogue. Does not discover or read files. */
public class DialogueCatalogLoader {
    private val codec = DialogueJsonCodec()
    private val current = AtomicReference<ValidatedCatalogue>()
    private val requests = AtomicLong()

    public class ContentSources(
        dialogues: Map<String, ByteArray>,
        texts: Map<String, ByteArray>,
        hostCatalog: ByteArray,
    ) {
        private val dialogueData = copy(dialogues)
        private val textData = copy(texts)
        private val hostCatalogData = hostCatalog.clone()

        /** Returns an unmodifiable map with newly cloned dialogue byte arrays on each call. */
        public fun dialogues(): Map<String, ByteArray> = copy(dialogueData)

        /** Returns an unmodifiable map with newly cloned text byte arrays on each call. */
        public fun texts(): Map<String, ByteArray> = copy(textData)

        /** Returns a fresh clone of the captured host-catalogue bytes. */
        public fun hostCatalog(): ByteArray = hostCatalogData.clone()

        override fun equals(other: Any?): Boolean =
            this === other ||
                (other is ContentSources &&
                    dialogueData == other.dialogueData &&
                    textData == other.textData &&
                    hostCatalogData === other.hostCatalogData)

        override fun hashCode(): Int =
            31 * (31 * dialogueData.hashCode() + textData.hashCode()) + hostCatalogData.hashCode()

        override fun toString(): String =
            "ContentSources[dialogues=$dialogueData, texts=$textData, hostCatalog=$hostCatalogData]"

        private companion object {
            fun copy(source: Map<String, ByteArray>): Map<String, ByteArray> {
                val result = LinkedHashMap<String, ByteArray>()
                source.forEach { (key, value) -> result[key] = value.clone() }
                return Collections.unmodifiableMap(result)
            }
        }
    }

    public class ValidatedCatalogue(
        entries: Map<String, ValidatedDialogue>,
        /** Fingerprint of this validated catalogue. */
        @get:JvmName("contentPin") public val contentPin: ContentPin,
        /** Reload request sequence associated with this catalogue. */
        @get:JvmName("generation") public val generation: Long,
    ) {
        /** Unmodifiable snapshot indexed by validated dialogue ID. */
        @get:JvmName("entries")
        public val entries: Map<String, ValidatedDialogue> = java.util.Map.copyOf(entries)

        override fun equals(other: Any?): Boolean =
            this === other ||
                (other is ValidatedCatalogue &&
                    entries == other.entries &&
                    contentPin == other.contentPin &&
                    generation == other.generation)

        override fun hashCode(): Int =
            31 * (31 * entries.hashCode() + contentPin.hashCode()) + generation.hashCode()

        override fun toString(): String =
            "ValidatedCatalogue[entries=$entries, contentPin=$contentPin, generation=$generation]"
    }

    public class ReloadResult(
        problems: List<Problem>,
        /** Validated catalogue candidate, or null when validation failed. */
        @get:JvmName("candidate") public val candidate: ValidatedCatalogue?,
        /** Whether this reload installed its candidate as the current catalogue. */
        @get:JvmName("activated") public val activated: Boolean,
    ) {
        /** Unmodifiable snapshot of reported validation problems. */
        @get:JvmName("problems")
        public val problems: List<Problem> = java.util.List.copyOf(problems)

        /**
         * Returns whether validation produced a candidate; a valid candidate need not have been
         * activated.
         */
        public fun isValid(): Boolean = candidate != null

        override fun equals(other: Any?): Boolean =
            this === other ||
                (other is ReloadResult &&
                    problems == other.problems &&
                    candidate == other.candidate &&
                    activated == other.activated)

        override fun hashCode(): Int =
            31 * (31 * problems.hashCode() + (candidate?.hashCode() ?: 0)) + activated.hashCode()

        override fun toString(): String =
            "ReloadResult[problems=$problems, candidate=$candidate, activated=$activated]"
    }

    /**
     * Returns the currently installed catalogue snapshot, or empty before the first successful
     * reload. A retained snapshot remains unchanged when a later reload installs a newer
     * generation.
     */
    public fun current(): Optional<ValidatedCatalogue> = Optional.ofNullable(current.get())

    /**
     * Copies input bytes, validates the entire bounded catalogue, then atomically installs it.
     * Invalid input retains the previous current value. Request sequence numbers order successful
     * installations: an older valid request cannot replace a newer installed generation, but a
     * newer invalid request does not prevent an older valid request from installing. Check
     * activated separately from isValid. Loading does not start runtime sessions or discover/read
     * filesystem paths.
     */
    public fun reload(sources: ContentSources): ReloadResult {
        val generation = requests.incrementAndGet()
        val dialogues = sources.dialogues()
        val texts = sources.texts()
        val host = sources.hostCatalog()
        val size =
            host.size.toLong() + dialogues.values.sumOf { it.size } + texts.values.sumOf { it.size }
        if (size > 16_777_216L || dialogues.isEmpty() || dialogues.size > 1024) {
            return ReloadResult(
                listOf(
                    Problem(
                        "CATALOGUE_LIMIT",
                        Severity.ERROR,
                        "manifest",
                        "/",
                        null,
                        "Catalogue must contain 1–1024 dialogues and at most 16 MiB",
                    )
                ),
                null,
                false,
            )
        }
        val context = codec.prepareContext(texts, host)
        if (!context.isValid()) return ReloadResult(context.problems, null, false)
        val problems = mutableListOf<Problem>()
        val entries = LinkedHashMap<String, ValidatedDialogue>()
        dialogues.forEach { (source, bytes) ->
            val decoded = codec.decodeDefinition(bytes, context.context!!)
            decoded.problems.forEach { problem ->
                problems +=
                    Problem(
                        problem.code,
                        problem.severity,
                        if (problem.file == "dialogue.json") source else problem.file,
                        problem.path,
                        problem.nodeId,
                        problem.message,
                    )
            }
            if (decoded.isValid()) {
                val validated = decoded.validated!!
                val id = validated.definition.id
                if (entries.putIfAbsent(id, validated) != null) {
                    problems +=
                        Problem(
                            "DIALOGUE_DUPLICATE",
                            Severity.ERROR,
                            source,
                            "/id",
                            null,
                            "Duplicate dialogue ID $id",
                        )
                }
            }
        }
        if (problems.any { it.severity == Severity.ERROR })
            return ReloadResult(problems, null, false)
        val pins = LinkedHashMap<String, String>()
        entries.forEach { (id, validated) -> pins[id] = validated.contentPin.sha256 }
        val pin =
            ContentFingerprint.hash(
                ContentFingerprint.canonicalBytes(
                    mapOf("manifestVersion" to 1, "dialogues" to pins)
                )
            )
        val candidate = ValidatedCatalogue(entries, pin, generation)
        while (true) {
            val old = current.get()
            if (old != null && old.generation > generation) {
                return ReloadResult(problems, candidate, false)
            }
            if (current.compareAndSet(old, candidate))
                return ReloadResult(problems, candidate, true)
        }
    }
}
