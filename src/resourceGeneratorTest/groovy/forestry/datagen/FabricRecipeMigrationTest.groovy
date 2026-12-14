import forestry.datagen.FabricRecipeMigration
import groovy.json.JsonOutput
import groovy.json.JsonSlurper

def parser = new JsonSlurper()
def fixtures = parser.parse(new File(args[0]))
def copy = { Map recipe -> FabricRecipeMigration.parseRecipe(JsonOutput.toJson(recipe)) }
def reject = { String path, Map recipe, String... fields ->
    try {
        FabricRecipeMigration.convert(path, recipe)
        throw new AssertionError("${path} accepted invalid ${fields} in ${recipe}")
    } catch (IllegalStateException expected) {
        assert expected.message.contains(path)
        fields.each { field -> assert expected.message.contains(field) }
    }
}
int checked = 0
int numeric = 0
int cases = 0
fixtures.each { fixture ->
    String path = "data/example/recipe/${fixture.recipe.type.split(':')[1]}.json"
    String canonical = JsonOutput.toJson(fixture.recipe)
    def current = copy(fixture.recipe)
    FabricRecipeMigration.convert(path, current)
    assert JsonOutput.toJson(current) == canonical
    reject(path, copy(fixture.recipe + [id: null]), 'id')
    fixture.aliases.each { pair ->
        def mixed = fixture.recipe + [(pair.old): pair.value]
        def legacy = mixed.clone()
        legacy.remove(pair.current)
        def single = copy(legacy)
        FabricRecipeMigration.convert(path, single)
        assert !single.containsKey(pair.old) && single.containsKey(pair.current)
        def both = copy(mixed)
        FabricRecipeMigration.convert(path, both)
        assert JsonOutput.toJson(both) == canonical : "${path} changed the current ${pair.current} spelling"
        reject(path, copy(mixed + [(pair.current): pair.conflict]), pair.old, pair.current)
        [pair.old, pair.current].each { field ->
            def source = field == pair.old ? legacy : fixture.recipe
            reject(path, copy(source + [(field): null]), field)
            reject(path, copy(mixed + [(field): null]), field)
            if (pair.containsKey('minimum')) {
                [pair.minimum, Integer.MAX_VALUE].each { value ->
                    def valid = copy(source + [(field): value])
                    FabricRecipeMigration.convert(path, valid)
                    assert valid[pair.current] == value
                }
                [pair.minimum - 1, 1.5, 99.9, 2147483648L, 4294967297L, 18446744073709551617G, '1', true].each { value ->
                    reject(path, copy(source + [(field): value]), field)
                    reject(path, copy(mixed + [(field): value]), field)
                }
                numeric++
            }
        }
        checked++
    }
    fixture.cases?.each { spec ->
        def sample = copy(fixture.recipe)
        spec.remove?.each { sample.remove(it) }
        sample.putAll(spec.set ?: [:])
        if (spec.error) {
            reject(path, sample, spec.error)
        } else {
            FabricRecipeMigration.convert(path, sample)
            if (spec.grid_type) assert sample.recipe.type == spec.grid_type
        }
        cases++
    }
}
assert fixtures.size() == 11 && checked == 32 && numeric == 20 && cases == 62

// Only the old carpenter liquid accepts {} for no input. A present modern ingredient always requires fluid.
reject('example:dry', [type: 'forestry:carpenter', liquid: [:], fluid_ingredient: [ingredient: [fluid: 'minecraft:water']]],
    'liquid', 'fluid_ingredient')
reject('example:unit', [type: 'forestry:still', input: [id: 'minecraft:water', amount: 50],
    fluid_ingredient: [schema: 2, unit: 'mB', amount: 50, ingredient: [fluid: 'minecraft:water']]], 'input', 'fluid_ingredient')

// Addons own their codecs. A field that looks like a vanilla fluid stack may have different semantics.
def dynamic = [type: 'example:dynamic', stack: [id: 'minecraft:water', amount: 50]]
def custom = [type: 'forestry:squeezer', output: dynamic, fluid_product: dynamic.clone()]
FabricRecipeMigration.convert('example:dynamic', custom)
assert !custom.containsKey('output') && custom.fluid_product == dynamic
custom.output = [type: 'example:dynamic', stack: [id: 'minecraft:water', amount: 4050, schema: 2, unit: 'droplet']]
reject('example:dynamic', custom, 'output', 'fluid_product')
def opaque = [type: 'example:opaque', stack: [amount: 1.5, components: null],
              payload: [count: 99.9, type: null, big: 18446744073709551617G, label: '18446744073709551617']]
def addon = copy([type: 'forestry:squeezer', output: opaque])
FabricRecipeMigration.convert('example:opaque', addon)
assert addon.fluid_product == opaque
reject('example:huge', copy([type: 'forestry:smelter', result: [ingredient: 'minecraft:diamond', count: 18446744073709551617G]]), 'count')
println "FORESTRY_RECIPE_MIGRATION_VERIFIED machines=${fixtures.size()} aliases=${checked} conflicts=${checked} numeric=${numeric} cases=${cases} dry=true unit=true addon=true"

// Parse full JSON tokens through the same reader as datagen. A long that already wrapped cannot be repaired later.
def still = { String input, String output, String steps ->
    FabricRecipeMigration.parseRecipe("""{
        "type":"forestry:still","processing_steps":${steps},
        "fluid_ingredient":{"schema":2,"unit":"droplet","amount":${input},"ingredient":{"fluid":"minecraft:water"}},
        "result_fluid":{"schema":2,"unit":"droplet","amount":${output},"id":"minecraft:lava"}
    }""")
}
def invalidAmounts = ['1.25', '1e-1', '9007199254740993.1', '-0.1', '0', '-1', '9223372036854775808',
    '18446744073709551617', '-18446744073709551615', '1e100', '"1"', 'true', 'null', '[]', '{}']
invalidAmounts.each { value ->
    reject('example:input', still(value, '1', '1'), 'fluid_ingredient', 'amount')
    reject('example:product', still('1', value, '1'), 'result_fluid', 'amount')
}
['9007199254740993', '9223372036854775807', '9.007199254740993e15'].each { value ->
    def precise = still(value, value, '1')
    FabricRecipeMigration.convert('example:precise', precise)
    assert precise.fluid_ingredient.amount == new BigDecimal(value)
    assert precise.result_fluid.amount == new BigDecimal(value)
}
String limit = Math.floorDiv(Long.MAX_VALUE, 2L).toString()
String over = (Math.floorDiv(Long.MAX_VALUE, 2L) + 1L).toString()
FabricRecipeMigration.convert('example:boundary', still(limit, limit, '2'))
reject('example:batch_input', still(over, '1', '2'), 'fluid_ingredient', 'processing_steps')
reject('example:batch_product', still('1', over, '2'), 'result_fluid', 'processing_steps')
reject('example:cycles', still('1', '1', '4294967297'), 'processing_steps', 'invalid')
reject('example:ferment', [type: 'forestry:fermenter', fermentationValue: 1.1], 'fermentation_value', 'invalid')
reject('example:legacy', [type: 'forestry:still', input: [id: 'minecraft:water', amount: Math.floorDiv(Long.MAX_VALUE, 81L) + 1L]],
    'fluid_ingredient', 'amount')
reject('example:dynamic_stack', [type: 'forestry:squeezer', output: [stack: [id: 'minecraft:water', amount: 0.5]]],
    'fluid_product', 'amount')
println "FORESTRY_FLUID_AMOUNTS_VERIFIED invalidTokens=${invalidAmounts.size()} inputs=true products=true batches=true"
