package com.nutra.app

import com.nutra.app.core.database.TurkishFoodSeedCatalog
import com.nutra.app.domain.intelligence.ClassifiedFood
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.model.FoodItem

/**
 * Shared lazily-initialized 621-food catalog and culinary classification fixture for JVM unit tests
 * so suites do not re-index or re-classify the entire asset catalog on every test method.
 */
internal object TestCatalogFixtures {
    val indexedFoods: List<FoodItem> by lazy {
        TurkishFoodSeedCatalog.initialFoods.mapIndexed { idx, item -> item.copy(id = idx + 1L) }
    }

    val foodsByCode: Map<String, FoodItem> by lazy {
        indexedFoods.mapNotNull { food -> food.catalogCode?.let { it to food } }.toMap()
    }

    val classifier: FoodCulinaryClassifier by lazy { FoodCulinaryClassifier() }

    val classifiedFoods: List<ClassifiedFood> by lazy {
        classifier.classifyCatalog(indexedFoods)
    }

    val classifiedByCode: Map<String, ClassifiedFood> by lazy {
        classifiedFoods.mapNotNull { cf -> cf.food.catalogCode?.let { it to cf } }.toMap()
    }
}
