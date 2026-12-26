# Nimbus AI benchmark

Each file in `bench/results/` names its version, phone, model and method. The benchmark app for 1.x is in the tag `v1.3.0-beta.1`.

## Quality test

`bench/quality.py` asks 36 fixed questions through the sample app, with temperature 0. It ends with an error if a set is below its limit.

| Set | Question | At least |
|---|---|---|
| Recall | 12 amounts from a list of 150 payments, about 3,250 tokens, in one chat | 11 of 12 |
| Tools | The right one of 4 tools with the right arguments, or no tool | 9 of 10 |
| Schema | A receipt as JSON that fits the schema | 8 of 8 |
| Schema values | Shop, total, currency, tax and number of lines are right | 7 of 8 |
| Pictures | Totals, shapes, a count and printed text | 5 of 6 |

The limits come from the first run with 2.0: 12, 10, 8, 7 and 6. In that run, the model wrote a tax of 0 for one receipt without a tax.

1. Install the dev app and the sample: [Development](../docs/DEVELOPMENT.md#build).
2. In the sample, select **Ask for access**, and allow chat and pictures.
3. Run the test:

   ```bash
   uv run bench/quality.py --label <version>
   ```

## Limits

- Results come from one phone. Other chips give other numbers.
- The quality test is small. It finds a broken version, but it does not compare models.
