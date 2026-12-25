# ML Corner Detection Pipeline (`DocCornerNet-CoordClass`)

Цей каталог адаптує синтетичний датасет із [`../generate_dataset.py`](../generate_dataset.py) до легкої архітектури **[DocCornerNet-CoordClass](https://github.com/mapo80/DocCornerNet-CoordClass)** (`MobileNetV2` + `Mini-FPN` + `SimCC`):

- **Вхід:** RGB `224×224` (або `256×256`)
- **Вихід:** єдиний тензор `[1, 9]` → `[x0, y0, x1, y1, x2, y2, x3, y3, presence]` (`TL, TR, BR, BL` у `[0, 1]`)
- **Розмір:** `~0.98 MB` (`~495K` параметрів)
- **Швидкість на CPU:** `~4.2 ms` (LiteRT / TFLite + XNNPACK)
- **Ліцензія:** MIT

## 1. Генерація датасету (зі складними фонами)

Скрипт автоматично включає складні фони `sharp_lines_desk` (різкі лінії/шви позаду аркуша), `patterned_blanket` (строкатий візерунок) та `overlapping_sheets` (інші аркуші позаду), а також експортує нормалізовані мітки `corners_{train,val,test}.csv`:

```bash
python3 scripts/generate_dataset.py \
  --input ./pdfs \
  --output ./datasets/docscan_synth \
  --variants 20 \
  --preset mixed \
  --width 900 \
  --height 1200 \
  --save-previews
```

## 2. Конвертація у формат DocCornerNet (`224×224`)

```bash
python3 scripts/ml/prepare_doccornernet_data.py \
  --dataset ./datasets/docscan_synth \
  --output ./datasets/doccornernet_224 \
  --img-size 224
```

## 3. Донавчання та експорт (GPU / Google Colab / RunPod)

```bash
git clone https://github.com/mapo80/DocCornerNet-CoordClass.git
cd DocCornerNet-CoordClass
pip install -r requirements.txt

# Завантажити реальний відкритий датасет (рекомендовано змішувати з нашим синтетичним)
python train_ultra.py --hf_dataset mapo80/DocCornerDataset --download_hf ./hf_dataset

# Навчання mobile-пресету (alpha=0.35, 224px, ~0.98 MB)
python train_ultra.py \
  --hf_dataset ./hf_dataset \
  --output_dir ./checkpoints \
  --backbone mobilenetv2 \
  --alpha 0.35 \
  --img_size 224 \
  --num_bins 224 \
  --batch_size 256 \
  --epochs 100 \
  --augment

# Експорт у LiteRT/TFLite (Android) та ONNX (Linux Desktop)
python export.py --checkpoint ./checkpoints/mobilenetv2_224_best --output ./exported/doccornernet.tflite --format tflite
python export_onnx.py --checkpoint ./checkpoints/mobilenetv2_224_best --output ./exported/doccornernet.onnx
```

## 4. Перевірка ONNX-моделі на реальних фото (працює локально на CPU)

```bash
python3 scripts/ml/eval_doccornernet_onnx.py \
  --model ./exported/doccornernet.onnx \
  --images /path/to/raw_photos \
  --output ./onnx_eval \
  --img-size 224
```
