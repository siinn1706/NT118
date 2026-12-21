from sqlalchemy.dialects import postgresql

from app.services import ingredients as ingredients_svc


def test_fold_vietnamese_drops_diacritics_and_d_stroke():
    assert ingredients_svc.fold_vietnamese("Trứng gà ĐẬU phụ") == "trung ga dau phu"
    assert ingredients_svc.fold_vietnamese("Cà phê sữa đá") == "ca phe sua da"


def test_translate_maps_every_accented_letter_to_its_base():
    accented, base = ingredients_svc._VI_ACCENTED, ingredients_svc._VI_BASE
    assert len(accented) == len(base)
    assert "đ" in accented and "Đ" in accented
    for char, folded in zip(accented, base):
        assert ingredients_svc.fold_vietnamese(char) == folded


def test_search_filter_compares_folded_columns():
    expr = ingredients_svc._folded(ingredients_svc.Ingredient.name_vi).like("%trung%")
    sql = str(expr.compile(dialect=postgresql.dialect()))
    assert "lower(translate(ingredients.name_vi" in sql
