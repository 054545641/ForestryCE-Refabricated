package forestry.datagen

import groovy.json.JsonSlurper
import groovy.json.JsonSlurperClassic

/** Changes only declared Forestry recipe fields. Component, tag and genome payloads are opaque. */
final class FabricRecipeMigration {
    static final Set<String> MUTATIONS = ['forestry:bee_mutation', 'forestry:tree_mutation', 'forestry:butterfly_mutation'] as Set

    private static final Map<String, Map<String, String>> FIELDS = [
        'forestry:centrifuge': [time: 'processing_steps', input: 'ingredient'],
        'forestry:moistener': [resource: 'ingredient', product: 'result', time: 'processing_time'],
        'forestry:fabricator_smelting': [resource: 'ingredient', product: 'result_fluid', melting: 'melting_point'],
        'forestry:smelter': [inputs: 'ingredients', output: 'result', processingTime: 'processing_steps'],
        'forestry:squeezer': [time: 'processing_steps', resources: 'ingredients', output: 'fluid_product',
                              remnant: 'remnants', chance: 'remnants_chance'],
        'forestry:squeezer_container': [container: 'empty_container', time: 'processing_steps', remnantsChance: 'remnants_chance'],
        'forestry:still': [time: 'processing_steps', input: 'fluid_ingredient', output: 'result_fluid'],
        'forestry:hygroregulator': [liquid: 'input_fluid', time: 'retain_time'],
        'forestry:carpenter': [time: 'processing_steps', liquid: 'fluid_ingredient'],
        'forestry:fabricator': [molten: 'fluid_ingredient'],
        'forestry:fermenter': [resource: 'ingredient', fermentationValue: 'fermentation_value', modifier: 'result_amount_multiplier',
                               fluidResource: 'fluid_ingredient', output: 'result_fluid']
    ]

    static boolean isMachine(String type) {
        FIELDS.containsKey(type)
    }

    private static final Set<String> FLUID_FIELDS = ['fluid_ingredient', 'input_fluid', 'result_fluid', 'fluid_product'] as Set
    private static final Set<String> INTEGER_FIELDS = ['processing_steps', 'processing_time', 'melting_point',
                                                        'fermentation_value', 'retain_time'] as Set

    static Map parseRecipe(String text) {
        def recipe = new JsonSlurper().parseText(text)
        // Groovy's fast integer parser can wrap a token such as 18446744073709551617 to 1.
        // The classic parser keeps such values as BigInteger, even in opaque addon payloads.
        if (isMachine(recipe.type) && (text =~ /[0-9]{19}/).find()) {
            return new JsonSlurperClassic().parseText(text)
        }
        recipe
    }

    static void convert(String path, Map recipe) {
        String type = recipe.type
        if (!isMachine(type) && !MUTATIONS.contains(type)) return
        if (MUTATIONS.contains(type)) {
            recipe.remove('id')
            return
        }

        validateMachineFields(path, type, recipe)
        recipe.remove('id')
        boolean legacyGrid = recipe.containsKey(type == 'forestry:carpenter' ? 'time' : 'molten')
        FIELDS[type].each { old, name ->
            if (!recipe.containsKey(old)) return
            def value = recipe.remove(old)
            if (name == 'fluid_ingredient' || name == 'input_fluid') {
                if (type == 'forestry:carpenter' && value == [:]) {
                    if (recipe.containsKey(name)) throw new IllegalStateException("${path}: conflicting ${old} and ${name}")
                    return
                }
                value = fluidInput(path, old, value)
            } else if (type == 'forestry:smelter' && name == 'result') {
                // Old CountedIngredient reads only ingredient and count. An unrelated tag key
                // must not become a second result selector during migration.
                value.remove('tag')
                if (value.ingredient instanceof String && value.ingredient.startsWith('#')) {
                    value.tag = value.remove('ingredient').substring(1)
                }
            }
            if (!recipe.containsKey(name)) {
                recipe[name] = value
            } else {
                // Like MachineRecipe.alias, keep the current declaration after comparing decoded values.
                // The generator runs without registries, so only normalize the known Forestry fields.
                try {
                    if (comparisonKey(type, name, value) != comparisonKey(type, name, recipe[name]))
                        throw new IllegalStateException("${path}: conflicting ${old} and ${name}")
                } catch (IllegalArgumentException error) {
                    throw new IllegalStateException("${path}: invalid ${old} or ${name}: ${error.message}", error)
                }
            }
        }
        validateFluidQuantities(path, type, recipe)
        if (type in ['forestry:carpenter', 'forestry:fabricator']) {
            if (!(recipe.recipe instanceof Map)) throw new IllegalStateException("${path}: missing or invalid recipe")
            Map grid = recipe.recipe
            if (!grid.containsKey('type') && legacyGrid) {
                boolean shaped = grid.pattern != null || grid.key != null
                if (shaped == (grid.ingredients != null)) throw new IllegalStateException("${path}: ambiguous recipe.type")
                grid.type = shaped ? 'minecraft:crafting_shaped' : 'minecraft:crafting_shapeless'
            }
            String kind = grid.type instanceof String ? identifier(grid.type) : null
            if (!(kind in ['minecraft:crafting_shaped', 'minecraft:crafting_shapeless']))
                throw new IllegalStateException("${path}: unsupported recipe.type ${grid.type}")
            grid.type = kind
            if (type == 'forestry:carpenter' && recipe.containsKey('result')) {
                if (!legacyGrid) throw new IllegalStateException("${path}: use recipe.result instead of result")
                // Legacy circuit boards keep their tier on the outer result.
                grid.result = recipe.remove('result')
            }
            String slot = type == 'forestry:carpenter' ? 'box' : 'plan'
            if (recipe[slot] == []) recipe.remove(slot)
        }
        if (type == 'forestry:squeezer' && recipe.remnants == [:]) recipe.remove('remnants')
    }

    private static void rejectNull(Map fields, String key) {
        if (fields.containsKey(key) && fields[key] == null) throw new IllegalArgumentException("null ${key}")
    }

    // Validate both spellings before any rename, including declarations with just one spelling.
    private static void validateMachineFields(String path, String type, Map recipe) {
        String field = 'machine field'
        try {
            rejectNull(recipe, 'id')
            if (type == 'forestry:carpenter') {
                rejectNull(recipe, 'box')
                rejectNull(recipe, 'result')
            }
            if (type == 'forestry:fabricator') rejectNull(recipe, 'plan')
            if (type == 'forestry:squeezer_container') rejectNull(recipe, 'remnants')
            if (type == 'forestry:centrifuge') {
                rejectNull(recipe, 'products')
                if (recipe.products instanceof List) recipe.products.eachWithIndex { product, index ->
                    field = "products[${index}]"
                    if (product instanceof Map) rejectNull(product, 'type')
                }
            }
            if (type == 'forestry:hygroregulator') {
                for (String key : ['humidity_steps', 'temperature_steps']) {
                    field = key
                    if (recipe.containsKey(key)) integer(recipe[key], Byte.MIN_VALUE, Byte.MAX_VALUE)
                }
            }
            FIELDS[type].each { old, name ->
                for (String key : [old, name]) {
                    if (!recipe.containsKey(key)) continue
                    field = "${key} (${key == old ? name : old})"
                    rejectNull(recipe, key)
                    def value = recipe[key]
                    if (name in INTEGER_FIELDS) integer(value, name == 'retain_time' ? 0 : 1, Integer.MAX_VALUE)
                    if (type == 'forestry:smelter' && name == 'ingredients') validateSmelterInputs(value)
                    if (type == 'forestry:smelter' && name == 'result') validateSmelterResult(value, key == old)
                    if (name in FLUID_FIELDS && value instanceof Map) validateFluidFields(name, value, key == old)
                }
            }
        } catch (IllegalArgumentException error) {
            throw new IllegalStateException("${path}: invalid ${field}: ${error.message}", error)
        }
    }

    private static void validateSmelterInputs(Object value) {
        if (!(value instanceof List) || value.size() < 1 || value.size() > 9)
            throw new IllegalArgumentException('expected 1 to 9 ingredients')
        value.eachWithIndex { entry, index ->
            if (!(entry instanceof Map) || entry.ingredient == null) throw new IllegalArgumentException("missing [${index}].ingredient")
            checkCount(entry.count, "[${index}].count", Integer.MAX_VALUE)
        }
    }

    private static void validateSmelterResult(Object value, boolean legacy) {
        if (!(value instanceof Map)) throw new IllegalArgumentException('expected a result object')
        rejectNull(value, 'ingredient')
        if (legacy) {
            if (!value.containsKey('ingredient')) throw new IllegalArgumentException('missing ingredient')
        } else {
            rejectNull(value, 'tag')
            if (value.containsKey('tag') == value.containsKey('ingredient'))
                throw new IllegalArgumentException('expected one result tag or ingredient')
        }
        // The old CountedIngredient requires count. Only the current Result defaults to one.
        checkCount(value.getOrDefault('count', legacy ? null : 1), 'count', 99)
    }

    private static void checkCount(Object value, String field, int max) {
        try {
            integer(value, 1, max)
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("${field}: ${error.message}", error)
        }
    }

    private static void validateFluidFields(String name, Map value, boolean legacy) {
        if (name == 'fluid_product') {
            rejectNull(value, 'type')
            if (value.getOrDefault('type', 'forestry:fluid') != 'forestry:fluid') return
            if (value.stack instanceof Map) {
                rejectNull(value.stack, 'id')
                rejectNull(value.stack, 'components')
            }
        } else if (!legacy && name in ['fluid_ingredient', 'input_fluid']) {
            if (!(value.ingredient instanceof Map)) throw new IllegalArgumentException('invalid ingredient')
            rejectNull(value.ingredient, 'fluid')
            rejectNull(value.ingredient, 'tag')
            rejectNull(value.ingredient, 'components')
            if (value.ingredient.containsKey('fluid') == value.ingredient.containsKey('tag'))
                throw new IllegalArgumentException('expected one ingredient.fluid or ingredient.tag')
        } else {
            rejectNull(value, 'id')
            rejectNull(value, 'components')
        }
    }

    private static Object comparisonKey(String type, String field, Object value) {
        switch (field) {
            case 'input_fluid':
            case 'fluid_ingredient':
                return fluidKey(value, true)
            case 'result_fluid':
                return type == 'forestry:fermenter' ? identifier(value) : fluidKey(value, false)
            case 'fluid_product':
                // A custom product owns its entire payload, even if it happens to contain a stack.
                if (value.getOrDefault('type', 'forestry:fluid') != 'forestry:fluid') return value
                return [stack: fluidKey(value.stack, false)]
            case 'ingredient':
                return ingredientKey(value)
            case 'ingredients':
                return value.collect { entry -> type == 'forestry:smelter'
                    ? [ingredient: ingredientKey(entry.ingredient), count: entry.count] : ingredientKey(entry) }
            case 'result':
                if (type == 'forestry:smelter') {
                    def input = value.containsKey('tag') ? '#' + value.tag : value.ingredient
                    return [ingredient: ingredientKey(input), count: value.getOrDefault('count', 1)]
                }
                // Moistener result, squeezer remnants and empty containers are ItemStackTemplate values.
            case 'remnants':
            case 'empty_container':
                if (value == [:]) return value
                Map item = value instanceof String ? [id: value] : value
                return [id: identifier(item.id), count: item.getOrDefault('count', 1), components: item.getOrDefault('components', [:])]
            default:
                return value
        }
    }

    private static String identifier(String value) {
        value.startsWith(':') ? 'minecraft' + value : value.contains(':') ? value : 'minecraft:' + value
    }

    private static Object ingredientKey(Object value) {
        if (value instanceof List) {
            def items = value.collect { ingredientKey(it) }
            return items.size() == 1 ? items[0] : items
        }
        if (!(value instanceof String)) return value
        value.startsWith('#') ? '#' + identifier(value.substring(1)) : identifier(value)
    }

    private static long integer(Object raw, long min, long limit) {
        if (!(raw instanceof Number)) throw new IllegalArgumentException("expected an integer, got ${raw}")
        long amount
        try {
            BigDecimal number = raw instanceof Float || raw instanceof Double ? new BigDecimal(raw.doubleValue()) : new BigDecimal(raw.toString())
            amount = number.longValueExact()
        } catch (ArithmeticException | NumberFormatException error) {
            throw new IllegalArgumentException("invalid integer ${raw}", error)
        }
        if (amount < min || amount > limit) throw new IllegalArgumentException("expected ${min} to ${limit}, got ${raw}")
        amount
    }

    private static long droplets(Object value, boolean input) {
        if (!(value instanceof Map)) throw new IllegalArgumentException('invalid fluid declaration')
        def schema = value.getOrDefault('schema', 1)
        def unit = value.getOrDefault('unit', 'mB')
        // FluidIngredient defaults to a bucket. FluidTemplate (including the old input stack) has no default.
        def amount = value.getOrDefault('amount', input ? (schema == 1 ? 1000 : 81000) : null)
        if (schema == 1 && unit == 'mB') return integer(amount, 1, Math.floorDiv(Long.MAX_VALUE, 81L)) * 81L
        if (schema == 2 && unit == 'droplet') return integer(amount, 1, Long.MAX_VALUE)
        throw new IllegalArgumentException("unsupported fluid schema/unit ${schema}/${unit}")
    }

    private static void validateFluidQuantities(String path, String type, Map recipe) {
        long cycles = type == 'forestry:still' ? recipe.getOrDefault('processing_steps', 1) : 1
        String field
        try {
            FIELDS[type].each { old, name ->
                if (!(name in FLUID_FIELDS) || !recipe.containsKey(name)) return
                if (type == 'forestry:fermenter' && name == 'result_fluid') return // registry ID only
                field = "${name}.amount (${old})"
                def value = recipe[name]
                if (name == 'fluid_product') {
                    if (!(value instanceof Map) || value.getOrDefault('type', 'forestry:fluid') != 'forestry:fluid') return
                    value = value.stack
                }
                long amount = droplets(value, name == 'input_fluid' || name == 'fluid_ingredient')
                if (amount > Math.floorDiv(Long.MAX_VALUE, cycles))
                    throw new IllegalArgumentException('batch overflows processing_steps')
            }
        } catch (IllegalArgumentException error) {
            throw new IllegalStateException("${path}: invalid ${field}: ${error.message}", error)
        }
    }

    private static Map fluidKey(Object value, boolean input) {
        long amount = droplets(value, input)
        if (input && !(value.ingredient instanceof Map)) throw new IllegalArgumentException('invalid fluid ingredient')
        Map selector = input ? value.ingredient : value
        def fluid = input ? selector.fluid : selector.id
        def tag = input ? selector.tag : null
        if ((fluid == null) == (tag == null)) throw new IllegalArgumentException('expected one fluid or tag')
        return [amount: amount, fluid: fluid == null ? null : identifier(fluid), tag: tag == null ? null : identifier(tag),
                components: selector.getOrDefault('components', [:])]
    }

    private static Map fluidInput(String path, String name, Object stack) {
        if (!(stack instanceof Map) || !stack.id || !stack.containsKey('amount'))
            throw new IllegalStateException("${path}: invalid ${name} fluid stack")
        // Keep the original unit. Unversioned stacks and ingredients both default to mB.
        Map selector = [fluid: stack.remove('id')]
        if (stack.containsKey('components')) selector.components = stack.remove('components')
        stack.ingredient = selector
        stack
    }
}
