package com.moshy.drugcalc.calc.datacontroller

import com.moshy.drugcalc.types.calccommand.CalcLimits
import com.moshy.drugcalc.types.calccommand.CycleDescription
import com.moshy.drugcalc.types.calccommand.RampedDose
import com.moshy.drugcalc.types.dataentry.*
import com.moshy.drugcalc.types.datasource.*
import com.moshy.containers.*
import com.moshy.ProxyMap
import com.moshy.drugcalc.calctest.*
import com.moshy.drugcalc.calctest.DataControllerTestSupport.RoFlag
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_NONE
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.newTestController
import com.moshy.drugcalc.commontest.*
import com.moshy.drugcalc.dbtest.getTestingDataSource
import kotlinx.coroutines.test.runTest

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
// unstarred import so it takes precedence for assert(DoesNotThrow|Throws)
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.assertDoesNotThrow
import java.util.EnumSet

import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toDuration

internal class DataControllerTest {
    @Test
    fun `read-only data controller operations`() = runTestWithTempController(RO_ALL) {
        getCompoundNames()
        getBlendNames()
        getFrequencyNames()
        `resolveNamesForCycle basic`()
        `resolveNames basic`()
        `resolveNames expand`()
        `resolveNames f-missing`()
        `resolveNames +auxData`()
        `resolveNames +auxData override`()
        `resolveNames +xfrm`()
        `resolveNames +xfrm no-fail`()
        `validate compounds consistency`()
        `putEntries f-ro`()
        `updateCompounds f-ro`()
        `removeEntries f-ro`()
        `clearEntries f-ro`()
    }

    private suspend fun DataController.getCompoundNames() {
        val actual = getCompoundNames()
        assertEquals(DataControllerTestSupport.expectedCompoundNames, actual)
    }

    private suspend fun DataController.getBlendNames() {
        val actual = getBlendNames()
        assertEquals(DataControllerTestSupport.expectedBlendNames, actual)
    }

    private suspend fun DataController.getFrequencyNames() {
        val actual = getFrequencyNames()
        assertEquals(DataControllerTestSupport.expectedFrequencyNames, actual)
    }

    // TODO: coverage +auxData
    private suspend fun DataController.`resolveNamesForCycle basic`() {
        val t1 = 1.toDuration(DurationUnit.DAYS)
        val cycle = listOf(
            CycleDescription(
                compoundOrBlend = "testosterone",
                variantOrTransformer = "enanthate",
                dose = 1.0,
                start = t1,
                duration = t1,
                freqName = FrequencyName("every day"),
                doseRamp = RampedDose(0.5, FrequencyName("every 3 days"))
            ),
            CycleDescription(
                prefix = CycleDescription.PREFIX_BLEND,
                compoundOrBlend = "sustanon 250",
                dose = 1.0,
                start = t1,
                duration = t1,
                freqName = FrequencyName("every other day")
            ),
            CycleDescription(
                prefix = CycleDescription.PREFIX_TRANSFORMER,
                compoundOrBlend = "ligma",
                variantOrTransformer = "median",
                start = t1,
                duration = t1,
                freqName = FrequencyName("every week")
            )
        )
        val cNamesExpected = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
            // blend expansion
            CompoundName(CompoundBase("testosterone"), "propionate"),
            CompoundName(CompoundBase("testosterone"), "phenylpropionate"),
            CompoundName(CompoundBase("testosterone"), "isocaproate"),
            CompoundName(CompoundBase("testosterone"), "decanoate"),

            )
        val bNames = setOf(
            BlendName("sustanon 250"),
        )
        val fNames = setOf(
            FrequencyName("every day"),
            FrequencyName("every other day"),
            FrequencyName("every 3 days"),
            FrequencyName("every week"),
        )
        val data = resolveNamesForCycle(cycle)
        assertAll(
            { assertEquals(cNamesExpected, data.compounds.keys) },
            { assertEquals(bNames, data.blends.keys) },
            { assertEquals(fNames, data.frequencies.keys) }
        )
    }

    private suspend fun DataController.`resolveNames basic`() {
        val cNames = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
        )
        val cNamesExpected = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
            // blend expansion
            CompoundName(CompoundBase("testosterone"), "propionate"),
            CompoundName(CompoundBase("testosterone"), "phenylpropionate"),
            CompoundName(CompoundBase("testosterone"), "isocaproate"),
            CompoundName(CompoundBase("testosterone"), "decanoate"),

            )
        val bNames = setOf(
            BlendName("sustanon 250"),
        )
        val fNames = setOf(
            FrequencyName("every day"),
            FrequencyName("every other day"),
        )
        val data = resolveNames(cNames, bNames, fNames)
        assertAll(
            { assertEquals(cNamesExpected, data.compounds.keys) },
            { assertEquals(bNames, data.blends.keys) },
            { assertEquals(fNames, data.frequencies.keys) }
        )
    }

    private suspend fun DataController.`resolveNames expand`() {
        val auxData = Data(
            blends = mapOf(
                BlendName("fred") to
                        BlendValue(mapOf(
                            CompoundName("waldo") to 1.0,
                            CompoundName("wally") to 1.0,
                        )),
            )
        )
        val bNames = setOf(BlendName("fred"))
        assertDoesNotThrow {
            resolveNames(
                cNames = DataController.Companion.DONT_EXPAND_BLEND_COMPOUNDS, bNames = bNames, auxData = auxData
            )
        }
        CheckArg.throws<IllegalArgumentException, _>(Unit,
            "unresolved compounds: [CompoundName(waldo), CompoundName(wally)]"
        ).invokeSuspend { resolveNames(bNames = bNames, auxData = auxData) }
    }

    private suspend fun DataController.`resolveNames f-missing`() {
        val cNames = setOf(
            CompoundName("testosterone"),
        )
        val bNames = setOf(
            BlendName("waldo"),
        )
        val fNames = setOf(
            FrequencyName("waldo"),
        )
        CheckArg.throws<IllegalArgumentException, _>(Unit,
            "unresolved compounds: [CompoundName(testosterone)]"
        ).invokeSuspend { resolveNames(cNames = cNames) }
        CheckArg.throws<IllegalArgumentException, _>(Unit,
            "unresolved blends: [waldo]"
        ).invokeSuspend { resolveNames(bNames = bNames) }
        CheckArg.throws<IllegalArgumentException, _>(Unit,
            "unresolved frequencies: [waldo]"
        ).invokeSuspend { resolveNames(fNames = fNames) }
    }

    private suspend fun DataController.`resolveNames +auxData`() {
        val auxData = Data(
            compounds = mapOf(
                CompoundName(CompoundBase("hello"), "world") to
                        CompoundInfo(1.toDuration(DurationUnit.DAYS)),
                CompoundName("goodbye") to
                        CompoundInfo(2.toDuration(DurationUnit.DAYS)),
            ),
            blends = mapOf(
                BlendName("waldo") to
                        BlendValue(mapOf(
                            CompoundName(CompoundBase("hello"), "world") to 6.9,
                            CompoundName(CompoundBase("testosterone"), "cypionate") to 4.20,
                        ))
            ),
            frequencies = mapOf(
                FrequencyName("soon") to
                        FrequencyValue(listOf(1_000_000.toDuration(DurationUnit.DAYS)))
            )
        )
        val cNames = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
            CompoundName("goodbye"),

        )
        val cNamesExpected = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
            // blend expansion
            CompoundName(CompoundBase("testosterone"), "propionate"),
            CompoundName(CompoundBase("testosterone"), "phenylpropionate"),
            CompoundName(CompoundBase("testosterone"), "isocaproate"),
            CompoundName(CompoundBase("testosterone"), "decanoate"),
            // auxData compound
            CompoundName("goodbye"),
            // auxData blend expansion
            CompoundName(CompoundBase("hello"), "world"),
            CompoundName(CompoundBase("testosterone"), "cypionate") ,
        )
        val bNames = setOf(
            BlendName("sustanon 250"),
            // auxData
            BlendName("waldo"),
        )
        val fNames = setOf(
            FrequencyName("every day"),
            // auxData
            FrequencyName("soon")
        )
        val data = resolveNames(cNames, bNames, fNames, emptySet(), auxData)
        assertAll(
            { assertEquals(cNamesExpected, data.compounds.keys) },
            { assertEquals(bNames, data.blends.keys) },
            { assertEquals(fNames, data.frequencies.keys) }
        )
    }

    private suspend fun DataController.`resolveNames +auxData override`() {
        val auxData = Data(
            compounds = mapOf(
                CompoundName(CompoundBase("testosterone"), "propionate") to
                    CompoundInfo(99.toDuration(DurationUnit.DAYS)),
                CompoundName("waldo") to
                    CompoundInfo(123.toDuration(DurationUnit.DAYS))
            ),
            blends = mapOf(
                BlendName("sustanon 250") to
                        BlendValue(mapOf(
                            CompoundName("waldo") to 1.0,
                            CompoundName(CompoundBase("testosterone"), "propionate") to 1.0,
                            CompoundName(CompoundBase("testosterone"), "isocaproate") to 1.0,
                        ))
            ),
            frequencies = mapOf(
                FrequencyName("every day") to
                        FrequencyValue(listOf(1_000_000.toDuration(DurationUnit.DAYS)))
            )
        )
        val cNames = setOf(
            CompoundName("waldo"),

            )
        val cNamesExpected = setOf(
            CompoundName("waldo"),
            CompoundName(CompoundBase("testosterone"), "isocaproate"),
            CompoundName(CompoundBase("testosterone"), "propionate"),
        )
        val bNames = setOf(
            BlendName("sustanon 250"),
        )
        val fNames = setOf(
            FrequencyName("every day"),
        )
        val data = resolveNames(cNames, bNames, fNames, emptySet(), auxData)
        assertAll(
            { assertEquals(cNamesExpected, data.compounds.keys) },
            {
                assertEquals(99.toDuration(DurationUnit.DAYS),
                data.compounds[CompoundName(CompoundBase("testosterone"), "propionate")]!!.halfLife
                )
            },
            { assertEquals(bNames, data.blends.keys) },
            {
                assertEquals(
                    1.0,
                    data.blends[BlendName("sustanon 250")]!!.values.first()
                )
            },
            { assertEquals(fNames, data.frequencies.keys) },
            {
                assertEquals(1_000_000.toDuration(DurationUnit.DAYS),
                    data.frequencies[FrequencyName("every day")]!!.first()
                )
            }
        )
    }

    private suspend fun DataController.`resolveNames +xfrm`() {
        val fNames = setOf(
            FrequencyName("every day"),
        )
        val fNamesXfrm = setOf(
            FrequencyName("every other day"),
        )
        val data = resolveNames(fNames = fNames, transformerFreqs = fNamesXfrm)
        assertSetsAreEqual(data.frequencies.keys, fNames + fNamesXfrm)
    }

    private suspend fun DataController.`resolveNames +xfrm no-fail`() {
        val fNames = setOf(
            FrequencyName("every day"),
        )
        val fNamesXfrm = setOf(
            FrequencyName("ligma"),
        )
        val data = resolveNames(fNames = fNames, transformerFreqs = fNamesXfrm)
        assertSetsAreEqual(data.frequencies.keys, fNames)
    }

    @Test
    fun `bulk variant lookup returns existing bases and omits missing`() = runTest {
        val source = getTestingDataSource()
        populateDatabase(source)

        assertTrue(source.getVariantsForCompounds(emptyList()).isEmpty())

        val variants = source.getVariantsForCompounds(
            listOf(
                CompoundBase("testosterone"),
                CompoundBase("anavar"),
                CompoundBase("does-not-exist"),
            )
        )
        assertEquals(
            setOf(CompoundBase("testosterone"), CompoundBase("anavar")),
            variants.keys
        )
        assertEquals(emptyList<String>().assertIsSortedSet(), variants.getValue(CompoundBase("anavar")))
        assertTrue("enanthate" in variants.getValue(CompoundBase("testosterone")))
    }

    @Test
    fun `validateAuxCompounds batches variant lookups`() = runTest {
        val baseSource = getTestingDataSource()
        populateDatabase(baseSource)
        val source = CountingVariantSource(baseSource)
        val controller = DataController(DataController.Config(), source)
        val info = CompoundInfo(1.toDuration(DurationUnit.DAYS))
        val aux = mapOf(
            CompoundName(CompoundBase("testosterone"), "enanthate") to info,
            CompoundName("anavar") to info,
            CompoundName(CompoundBase("does-not-exist"), "v") to info,
        )

        controller.resolveNames(auxData = Data(compounds = aux))

        assertEquals(1, source.bulkCalls)
        assertEquals(
            setOf(
                CompoundBase("testosterone"),
                CompoundBase("anavar"),
                CompoundBase("does-not-exist"),
            ),
            source.requestedBatches.single(),
        )
    }

    @Test
    fun `validateAuxCompounds caches existing variants and retries missing bases`() = runTest {
        val baseSource = getTestingDataSource()
        populateDatabase(baseSource)
        val source = CountingVariantSource(baseSource)
        val controller = DataController(DataController.Config(), source)
        val info = CompoundInfo(1.toDuration(DurationUnit.DAYS))
        val existing = mapOf(
            CompoundName(CompoundBase("testosterone"), "enanthate") to info,
            CompoundName("anavar") to info,
        )

        controller.resolveNames(auxData = Data(compounds = existing))
        controller.resolveNames(auxData = Data(compounds = existing))
        assertEquals(1, source.bulkCalls)

        val missing = mapOf(CompoundName(CompoundBase("new-compound")) to info)
        controller.resolveNames(auxData = Data(compounds = missing))
        controller.resolveNames(auxData = Data(compounds = missing))
        assertEquals(3, source.bulkCalls)
        assertEquals(
            listOf(
                setOf(CompoundBase("new-compound")),
                setOf(CompoundBase("new-compound")),
            ),
            source.requestedBatches.drop(1),
        )
    }

    @Test
    fun `validateAuxCompounds rejects mismatches after bulk lookup`() = runTest {
        val baseSource = getTestingDataSource()
        populateDatabase(baseSource)
        val controller = DataController(DataController.Config(), CountingVariantSource(baseSource))
        val info = CompoundInfo(1.toDuration(DurationUnit.DAYS))
        val aux = mapOf(
            CompoundName(CompoundBase("testosterone"), "enanthate") to info,
            CompoundName(CompoundBase("anavar"), "ham") to info,
        )

        val ex = assertThrows<IllegalArgumentException> {
            controller.resolveNames(auxData = Data(compounds = aux))
        }
        assertEquals("compound anavar requires no variant (got ham)", ex.message)
    }

    @Test
    fun `putEntries batches variant cache updates for multiple compounds`() = runTest {
        val baseSource = getTestingDataSource()
        populateDatabase(baseSource)
        val source = CountingVariantSource(baseSource)
        val controller = DataController(DataController.Config(), source)
        val info = CompoundInfo(1.toDuration(DurationUnit.DAYS))
        val compounds = mapOf(
            CompoundName(CompoundBase("testosterone"), "new-variant") to info,
            CompoundName(CompoundBase("new-a")) to info,
            CompoundName(CompoundBase("new-b")) to info,
        )

        assertTrue(controller.putEntries(Data(compounds = compounds)))

        assertEquals(2, source.bulkCalls)
        assertEquals(
            listOf(
                setOf(
                    CompoundBase("testosterone"),
                    CompoundBase("new-a"),
                    CompoundBase("new-b"),
                ),
                setOf(
                    CompoundBase("new-a"),
                    CompoundBase("new-b"),
                ),
            ),
            source.requestedBatches,
        )
        val variants = controller.getVariantsForCompound(CompoundBase("testosterone"))
        assertTrue("enanthate" in variants)
        assertTrue("new-variant" in variants)
        assertTrue(controller.getVariantsForCompound(CompoundBase("new-a")).isEmpty())
        assertTrue(controller.getVariantsForCompound(CompoundBase("new-b")).isEmpty())
        assertEquals(2, source.bulkCalls)
    }

    @Test
    fun `removeEntries and clearEntries do not query variant source`() = runTest {
        val baseSource = getTestingDataSource()
        populateDatabase(baseSource)
        val source = CountingVariantSource(baseSource)
        val controller = DataController(DataController.Config(allowDbClear = true), source)
        val testosterone = CompoundBase("testosterone")

        assertTrue("enanthate" in controller.getVariantsForCompound(testosterone))
        assertEquals(1, source.bulkCalls)

        assertTrue(controller.removeEntries(
            cNames = setOf(CompoundName(CompoundBase("testosterone"), "enanthate"))
        ))
        assertEquals(1, source.bulkCalls)
        assertFalse("enanthate" in controller.getVariantsForCompound(testosterone))
        assertEquals(1, source.bulkCalls)

        assertTrue(controller.clearEntries())
        assertEquals(1, source.bulkCalls)
    }

    private suspend fun DataController.`validate compounds consistency`() {
        val t = 1.toDuration(DurationUnit.DAYS)
        val c1 = mapOf(
            CompoundName(CompoundBase("anavar"), "ham") to
                CompoundInfo(t)
        )
        val c2 = mapOf(
            CompoundName("testosterone") to
                CompoundInfo(t)
        )
        val c3 = mapOf(
            CompoundName("spam") to
                CompoundInfo(t),
            CompoundName(CompoundBase("spam"), "bacon") to
                CompoundInfo(t),
        )
        val c4 = mapOf(
            CompoundName(CompoundBase("spam"), "bacon") to
                CompoundInfo(t),
            CompoundName("spam") to
                CompoundInfo(t),
        )
        val cNamesDummy = setOf(CompoundName("bacon"))
        CheckArg.throws<IllegalArgumentException, _>(c1,
            "compound anavar requires no variant (got ham)"
        ).invokeSuspend { resolveNames(cNames = cNamesDummy, auxData = Data(compounds = this)) }
        CheckArg.throws<IllegalArgumentException, _>(c2,
            "compound testosterone requires a variant"
        ).invokeSuspend { resolveNames(cNames = cNamesDummy, auxData = Data(compounds = this)) }
        CheckArg.throws<IllegalArgumentException, _>(c3,
            "compound spam requires no variant (got bacon)"
        ).invokeSuspend { resolveNames(cNames = cNamesDummy, auxData = Data(compounds = this)) }
        CheckArg.throws<IllegalArgumentException, _>(c4,
            "compound spam requires a variant"
        ).invokeSuspend { resolveNames(cNames = cNamesDummy, auxData = Data(compounds = this)) }
    }

    // TODO: coverage: invalid auxData.compounds.+variants ro
    @Test
    fun putEntries() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val auxData = Data(
            compounds = mapOf(
                CompoundName(CompoundBase("hello"), "world") to
                        CompoundInfo(1.toDuration(DurationUnit.DAYS)),
                CompoundName(CompoundBase("goodbye")) to
                        CompoundInfo(2.toDuration(DurationUnit.DAYS)),
            ),
            blends = mapOf(
                BlendName("waldo") to
                        BlendValue(mapOf(
                            CompoundName(CompoundBase("hello"), "world") to 6.9,
                            CompoundName(CompoundBase("testosterone"), "cypionate") to 4.20,
                        ))
            ),
            frequencies = mapOf(
                FrequencyName("soon") to
                        FrequencyValue(listOf(1_000_000.toDuration(DurationUnit.DAYS)))
            )
        )
        assertTrue(putEntries(auxData))

        val cNames = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
            CompoundName(CompoundBase("goodbye")),
        )
        val cNamesExpected = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
            // blend expansion
            CompoundName(CompoundBase("testosterone"), "propionate"),
            CompoundName(CompoundBase("testosterone"), "phenylpropionate"),
            CompoundName(CompoundBase("testosterone"), "isocaproate"),
            CompoundName(CompoundBase("testosterone"), "decanoate"),
            // auxData compound
            CompoundName(CompoundBase("goodbye")),
            // auxData blend expansion
            CompoundName(CompoundBase("hello"), "world"),
            CompoundName(CompoundBase("testosterone"), "cypionate") ,
        )
        val bNames = setOf(
            BlendName("sustanon 250"),
            // auxData
            BlendName("waldo"),
        )
        val fNames = setOf(
            FrequencyName("every day"),
            // auxData
            FrequencyName("soon")
        )
        val data = resolveNames(cNames, bNames, fNames)
        assertAll(
            { assertEquals(cNamesExpected, data.compounds.keys) },
            { assertEquals(bNames, data.blends.keys) },
            { assertEquals(fNames, data.frequencies.keys) }
        )
    }

    @Test
    fun `putEntries bounds blend components and frequency values`() =
        runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val tooManyBlendComponents = BlendValue(
            (0..CalcLimits.DEFAULT.maxBlendComponents).associate { index ->
                CompoundName("c$index") to 1.0
            }
        )
        val blendError = try {
            putEntries(Data(blends = mapOf(BlendName("too-many") to tooManyBlendComponents)))
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertNotNull(blendError)
        assertTrue(blendError!!.message!!.contains("blend") && blendError.message!!.contains("components"))

        val tooManyFrequencyValues = FrequencyValue(
            List(CalcLimits.DEFAULT.maxFrequencyValues + 1) { 1.toDuration(DurationUnit.DAYS) }
        )
        val frequencyError = try {
            putEntries(Data(frequencies = mapOf(FrequencyName("too-many") to tooManyFrequencyValues)))
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertNotNull(frequencyError)
        assertTrue(
            frequencyError!!.message!!.contains("frequency") &&
                frequencyError.message!!.contains("values")
        )
    }

    private suspend fun DataController.`putEntries f-ro`() {
        assertThrows<UnsupportedOperationException> {
            putEntries(Data())
        }
    }

    @Test
    fun upsertCompounds() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val u0Name = CompoundName(CompoundBase("testosterone"), "enanthate")
        val u0Time = 999.toDuration(DurationUnit.DAYS)
        val u0TCmax = 3.toDuration(DurationUnit.HOURS)
        val u0Data = CompoundInfo(u0Time, tCmax = u0TCmax)
        val u1Name = CompoundName(CompoundBase("testosterone"), "propionate")
        val u1Time = 99.toDuration(DurationUnit.DAYS)
        val u1Data = CompoundInfo(u1Time)

        assertTrue(putEntries(Data(compounds = mapOf(u0Name to u0Data, u1Name to u1Data))))
        val compounds = resolveNames(cNames = setOf(u0Name, u1Name)).compounds

        assertAll(
            { assertEquals(u0Time, compounds[u0Name]?.halfLife) },
            { assertEquals(u0TCmax, compounds[u0Name]?.tCmax) },
            { assertEquals(u1Time, compounds[u1Name]?.halfLife) },
            { assertEquals(Duration.ZERO, compounds[u1Name]?.tCmax) }
        )
    }

    @Test
    fun updateCompounds() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val u0Name = CompoundName(CompoundBase("testosterone"), "enanthate")
        val u0Time = 999.toDuration(DurationUnit.DAYS)
        val u0TCmax = 5.toDuration(DurationUnit.HOURS)
        val u0Data = ProxyMap<CompoundInfo>("halfLife" to u0Time, "tCmax" to u0TCmax)
        val u1Name = CompoundName(CompoundBase("testosterone"), "propionate")
        val u1Time = 99.toDuration(DurationUnit.DAYS)
        val u1Data = ProxyMap<CompoundInfo>("halfLife" to u1Time)

        assertTrue(updateCompounds(mapOf(u0Name to u0Data, u1Name to u1Data)))
        val compounds = resolveNames(cNames = setOf(u0Name, u1Name)).compounds

        assertAll(
            { assertEquals(u0Time, compounds[u0Name]?.halfLife) },
            { assertEquals(u0TCmax, compounds[u0Name]?.tCmax) },
            { assertEquals(u1Time, compounds[u1Name]?.halfLife) },
            { assertEquals(Duration.ZERO, compounds[u1Name]?.tCmax) }
        )
    }

    @Test
    fun `updateCompounds missing`() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val u0Name = CompoundName(CompoundBase("testosterone"))
        val u0Time = 999.toDuration(DurationUnit.DAYS)
        val u0Data = ProxyMap<CompoundInfo>("halfLife" to u0Time)

        assertFalse(updateCompounds(mapOf(u0Name to u0Data)))
    }

    // updateCompounds is wrapped inside a mustWrite{} so no point to using RO_ALL to test its validation
    @Test
    fun `updateCompounds f-invalid`() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val u0Name = CompoundName(CompoundBase("testosterone"), "enanthate")
        val u0Time = (-1).toDuration(DurationUnit.DAYS)

        CheckArg.throws<IllegalArgumentException, Unit>(Unit,
            "nonpositive halfLife (-1d)"
        ).invokeSuspend {
            val u0Data = ProxyMap<CompoundInfo>("halfLife" to u0Time)
           updateCompounds(mapOf(u0Name to u0Data))
        }
        CheckArg.throws<IllegalArgumentException, Unit>(Unit,
            "negative tCmax (-1d)"
        ).invokeSuspend {
            val u0Data = ProxyMap<CompoundInfo>("tCmax" to u0Time)
            updateCompounds(mapOf(u0Name to u0Data))
        }
    }

    private suspend fun DataController.`updateCompounds f-ro`() {
        assertThrows<UnsupportedOperationException> {
            updateCompounds(emptyMap())
        }
    }

    @Test
    fun removeEntries() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val cNames = setOf(
            CompoundName(CompoundBase("testosterone"), "enanthate"),
            // in "sustanon 250" so this tests ordering of blend then compound del
            CompoundName(CompoundBase("testosterone"), "decanoate"),
        )
        val bNames = setOf(
            BlendName("sustanon 250"),
        )
        val fNames = setOf(
            FrequencyName("every day"),
            FrequencyName("every other day"),
        )
        assertTrue(removeEntries(cNames = cNames, bNames = bNames, fNames = fNames))
        assertFalse(getCompoundNames().isEmpty())
        // we only have one blend so a condition-less delete is indistinguishable from unique entry delete :(
        assertTrue(getBlendNames().isEmpty())
        assertFalse(getFrequencyNames().isEmpty())
    }

    @Test
    fun `removeEntries all-variant`() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val cNames = setOf(
            CompoundName.selectAllVariants("masteron")
        )
        assertTrue(removeEntries(cNames = cNames))
        assertDoesNotContain(getCompoundNames(), CompoundBase("masteron"))
    }

    @Test
    fun `removeEntries f-compound-missing`() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val cNames = setOf(
            CompoundName(CompoundBase("testosterone")),
        )
        assertFalse(removeEntries(cNames = cNames))
    }

    @Test
    fun `removeEntries f-compound-blend`() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val cNames = setOf(
            CompoundName.selectAllVariants("testosterone")
        )
        assertThrows<IllegalArgumentException> {
            removeEntries(cNames = cNames)
        }
    }

    @Test
    fun `removeEntries f-blend-missing`() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val bNames = setOf(
            BlendName("testosterone"),
        )
        assertFalse(removeEntries(bNames = bNames))
    }

    @Test
    fun `removeEntries f-frequency-missing`() = runTestWithTempController(RO(RoFlag.FORBID_CLEAR)) {
        val fNames = setOf(
            FrequencyName("never"),
        )
        assertFalse(removeEntries(fNames = fNames))
    }

    private suspend fun DataController.`removeEntries f-ro`() {
        assertThrows<UnsupportedOperationException> {
            removeEntries()
        }
    }

    @Test
    fun clearEntries() = runTestWithTempController(RO_NONE) {
        clearEntries()
        val names = getCompoundNames()
        assertTrue(names.isEmpty())
    }

    @Test
    fun `clearEntries invalidates name and variant search caches`() = runTestWithTempController(RO_NONE) {
        assertTrue(getCompoundNames().isNotEmpty())
        assertTrue(getBlendNames().isNotEmpty())
        assertTrue(getFrequencyNames().isNotEmpty())
        assertTrue(getVariantsForCompound(CompoundBase("testosterone")).isNotEmpty())

        assertTrue(clearEntries())

        assertTrue(getCompoundNames().isEmpty())
        assertTrue(getBlendNames().isEmpty())
        assertTrue(getFrequencyNames().isEmpty())
        assertThrows<NoSuchElementException> {
            getVariantsForCompound(CompoundBase("testosterone"))
        }
    }

    private suspend fun DataController.`clearEntries f-ro`() {
        assertThrows<UnsupportedOperationException> {
            assertFalse(clearEntries())
        }
    }

    @Test
    fun isEmpty() = runTestWithTempController(RO_NONE) {
        assertFalse(isEmpty())
        assertTrue(clearEntries())
        assertTrue(isEmpty())
    }

    private class CountingVariantSource(
        private val delegate: DataSourceDelegate
    ) : DataSourceDelegate by delegate {
        var bulkCalls = 0
        val requestedBatches = mutableListOf<Set<CompoundBase>>()

        override suspend fun getVariantsForCompounds(
            forNames: Collection<CompoundBase>
        ): Map<CompoundBase, ListAsSortedSet<String>> {
            bulkCalls++
            requestedBatches += forNames.toSet()
            return delegate.getVariantsForCompounds(forNames)
        }
    }

    companion object {

        private fun runTestWithTempController(
            ro: EnumSet<DataControllerTestSupport.RoFlag>,
            block: suspend DataController.() -> Unit
        ) =
            newTestController(ro).run {
                runTest {
                    block()
                }
            }
    }
}