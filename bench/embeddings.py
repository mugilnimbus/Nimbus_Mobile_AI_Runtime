"""How well Nimbus AI's vectors find the right note, asked through the sample app on a phone.

    ./gradlew :sample:installDebug -Pdev
    uv run --no-project python bench/embeddings.py                  # needs Nimbus AI Dev with the embedding model and access
    uv run --no-project python bench/embeddings.py --label 2.0.0    # also writes bench/results/2.0.0-embeddings.md

Each of the 50 questions has one right note among 200. The set is hard: three other notes about the same thing often share
more words with the question than the right one. The limit finds a change for the worse; it is not a goal.
"""
import argparse, json, os, subprocess, sys, time
from pathlib import Path

APP = "com.nimbus.ai.sample"
SERVER = "com.nimbus.ai.runtime.dev"
HERE = Path(__file__).parent
LIMIT = 42  # right notes in the first five, of 50, with labels and 768 numbers. 2.0.0-beta.1 had 46

# question | the right note | three other notes about the same things
SET = """
When must I renew my passport?|The travel document runs out on 14 May 2027, so apply for a new one in February.|The ID card photo must be 35 by 45 mm.|The visa for Japan is free for 90 days.|Passport control at the airport took an hour.
How do I reset the router?|Hold the small button on the back of the internet box for ten seconds until the light blinks.|The internet box stands behind the TV.|The new internet contract costs 39 euro a month.|The wifi name of the guest network is Sunflower.
What does the cat eat?|Mimi gets 60 g of dry food in the morning and wet food at night.|Mimi sleeps on the red chair.|Mimi was at the vet in March for a vaccine.|The dog next door eats too fast.
Who fixes our heating?|Call Mr Braun if the boiler shows error F28.|The radiators were painted white in 2021.|The electrician Mrs Vogel checked the fuse box.|The plumber repaired the kitchen tap.
Where did I park?|The car is on level 3 of the garage, space 118.|The bike is locked in the yard.|The garage closes at midnight.|The car needs new winter tyres.
What is my shoe size?|My feet need 43 in sneakers and 42.5 in boots.|My shirts are size M.|The black boots need new soles.|The sneakers cost 89 euro.
How long do I boil the eggs?|Seven minutes in hot water gives a soft yolk.|Pasta needs eleven minutes.|Buy ten eggs from the farm shop.|An omelette needs a spoon of milk.
What did the doctor say about my back?|Dr Lang advised swimming twice a week against the pain in my spine.|Dr Lang moved to a new practice.|The dentist found no cavities.|My knee hurts after running.
What present would my sister like?|Anna wished for a watercolour set for her birthday.|Anna lives in Leeds now.|Anna's birthday is on 3 June.|My brother wants a chess computer.
How much was the rent last year?|In 2025 we paid 1,140 euro a month for the flat.|The flat has three rooms.|The landlord is Mr Petersen.|The deposit was three months' rent.
Which train goes to work?|I take the S5 at 7:42 from platform 2.|The bus to the lake runs only in summer.|The office moved to the fifth floor.|A monthly ticket costs 63 euro.
What was the wine we liked?|The Riesling from the Moselle at Tom's dinner was wonderful.|Tom's dinner was on a Friday.|The beer garden opens in April.|Red wine leaves stains; use salt.
When is the bin collected?|Paper goes out every second Tuesday before six in the morning.|The bins stand beside the garage.|Glass goes to the container at the church.|The street is swept on Mondays.
How do I get into the holiday house?|The key is in a box beside the blue door, code 4471.|The holiday house has a sauna.|The holiday house costs 90 euro a night.|The house has a blue door and a garden.
Am I allergic to anything?|Penicillin gives me a rash.|I take vitamin D in winter.|The pharmacy closes at 18:30.|My blood type is A positive.
What did we agree about the budget?|The team may spend at most 20,000 euro until October.|The team meets on Wednesdays.|The team lunch was at the Italian place.|The project starts in October.
Which paint is on the bedroom wall?|The colour there is Misty Sage, matt, from the hardware store.|The bedroom window needs a new handle.|The living room carpet is grey.|The hardware store opens at 8.
Where is the warranty for the washing machine?|The papers of the laundry appliance are in the green folder, valid until 2028.|The washing machine is a Bosch.|Wash wool at 30 degrees.|The dishwasher leaks a little.
What was the film with the lighthouse?|We saw the black and white story about two keepers on an island.|The cinema has a discount on Tuesdays.|The lighthouse on the coast is open for visitors.|The series about chess has seven parts.
How do I make the bread rise?|Let the dough rest overnight in the fridge with little yeast.|The bakery sells rye loaves.|Cut the bread when it is cold.|The oven light is broken.
Who can water the plants?|Mrs Okoro next door will look after the flowers while we are away.|The basil needs sun.|The roses were planted in 2019.|We are away from 2 to 16 August.
What speed does the treadmill need?|I run at 9.5 km/h with an incline of one percent.|The gym is full after work.|The gym membership ends in July.|I run in the park on Sundays.
Why was the meeting moved?|Because the client's flight was cancelled, we talk on Thursday instead.|The meeting room is number 204.|The client is a hospital group.|The minutes are in the shared folder.
What is the tax number?|The finance office knows me as 12/345/67890.|The tax adviser is Mrs Keller.|The tax return must be sent by the end of July.|I got 312 euro back from the state.
How do I calm the baby?|Lena stops crying when you hum and walk with her.|Lena was born at 3.4 kg.|Lena has her first tooth.|The baby monitor needs two batteries.
What should I say in the interview?|Tell them how you cut the loading time of the shop in half.|The interview is on the second floor.|The job has 30 days of holiday.|The company makes medical devices.
Is there a good place for lunch nearby?|The noodle bar at the corner is quick and cheap at noon.|The canteen is closed for repairs.|I had soup for dinner.|The corner shop sells stamps.
How do I turn off the alarm?|Type 9021 and press the star within thirty seconds after you open the door.|The alarm was installed in 2022.|My alarm clock rings at 6:30.|The fire alarm is tested in May.
What was wrong with the laptop?|The battery was swollen, so they replaced it for free.|The laptop has 32 GB of memory.|The laptop bag is waterproof.|The printer has no more ink.
Where do the children learn to swim?|The course for beginners is in the Nordbad on Saturdays at ten.|The children like the zoo.|The school begins at eight.|The lake is 19 degrees warm.
What did I promise Paul?|I will help him move his furniture on the last weekend of the month.|Paul works at the airport.|Paul has a new phone number.|The furniture shop delivers on Mondays.
How much can the shelf carry?|Do not put more than 25 kg on one board.|The shelf is made of oak.|The shelf stands in the cellar.|The box with books is on the shelf.
What helps against moths?|Put cedar wood and lavender between the pullovers.|The pullover from Norway is blue.|Mosquitoes come in July.|The wardrobe has a mirror.
Which exam comes first?|Statistics is on 4 February, before all others.|The exam hall is in building C.|The professor speaks quickly.|I passed chemistry with a 2.0.
Why did the plane leave late?|Ice on the wings kept us on the ground for two hours.|The plane had 180 seats.|The flight to Oslo costs 120 euro.|The suitcase weighs 21 kg.
Wann hat Oma Geburtstag?|Großmutter wird am 9. September achtzig Jahre alt.|Oma wohnt in Kiel.|Omas Apfelkuchen braucht Zimt.|Opa sammelt alte Münzen.
Wie heißt das Passwort vom Gast-WLAN?|Besucher kommen mit dem Kennwort Sonnenblume77 ins Netz.|Das WLAN reicht nicht bis in den Garten.|Der Gast kommt am Freitag.|Das Gästezimmer hat ein neues Bett.
Was muss ich gegen Husten nehmen?|Dreimal am Tag einen Löffel Thymiansaft.|Die Apotheke ist am Markt.|Der Arzt hat mittwochs zu.|Das Fieber war am Abend weg.
Welche Reifen braucht das Rad?|Der Mantel hat die Größe 28 Zoll und 40 Millimeter.|Das Rad ist grün.|Der Radweg ist gesperrt.|Das Schloss kostet 45 Euro.
Wo liegt der Ersatzschlüssel?|Der zweite Schlüssel hängt bei Familie Yilmaz im zweiten Stock.|Das Schloss klemmt im Winter.|Der Keller ist feucht.|Familie Yilmaz hat zwei Kinder.
¿A qué hora cierra la biblioteca?|La sala de lectura abre de nueve a ocho de la tarde.|La biblioteca tiene tres pisos.|El libro costó doce euros.|La clase de español es los martes.
¿Qué necesito para la paella?|Compra arroz, azafrán, gambas y pimientos.|El restaurante está en la playa.|La cena fue muy larga.|El arroz con leche lleva canela.
¿Quién cuida al perro?|Mi primo Luis pasea a Toby mientras trabajo.|Toby tiene cinco años.|El gato duerme todo el día.|Luis vive en Sevilla.
Quand part le bateau ?|Le ferry quitte le port à 6 h 15.|Le port est très ancien.|Le billet coûte 32 euros.|La mer était calme.
Où ai-je rangé les photos ?|Les images de vacances sont sur le disque dur noir dans le tiroir.|L'appareil photo est un Canon.|Le tiroir est cassé.|Les vacances commencent samedi.
என் மருந்து எப்போது சாப்பிட வேண்டும்?|இரவு உணவுக்குப் பிறகு ஒரு மாத்திரை எடுக்க வேண்டும்.|மருத்துவர் திங்கட்கிழமை வருவார்.|கடையில் பால் வாங்க வேண்டும்.|பேருந்து எட்டு மணிக்கு வரும்.
मेरी गाड़ी की सर्विस कब है?|कार को 12 मार्च को मैकेनिक के पास ले जाना है।|कार का रंग नीला है।|पेट्रोल महंगा हो गया है।|बस स्टॉप पास में है।
How much did the roof repair cost?|Die Reparatur des Daches hat 2.300 Euro gekostet.|Das Dach ist aus Ziegeln.|Der Dachboden ist voll.|Der Zaun wurde 2020 gebaut.
What did grandmother cook on Sunday?|El domingo la abuela preparó sopa de lentejas.|La abuela vive en un pueblo.|El lunes llovió mucho.|Las lentejas están en el armario.
When does the museum open?|Le musée accueille les visiteurs à partir de dix heures.|Le musée a un petit café.|Le tableau est de 1890.|Le parc est derrière la gare.
""".strip().splitlines()


def adb(*args):
    serial = os.environ.get("ANDROID_SERIAL")
    return subprocess.run(["adb", *(["-s", serial] if serial else []), *args], capture_output=True, timeout=60, check=True).stdout


def ask(jobs, seconds=240):
    """Sends the jobs to the sample app: each one is a name, inputs and a size. Returns the vectors, the times and the errors."""
    adb("shell", f"run-as {APP} rm -f files/vectors.json")
    # `adb exec-in` can cut a file at 64 KB, so it goes through a folder that both can read.
    file = HERE.parent / "var" / "embed.json"
    file.write_text(json.dumps(jobs))
    adb("push", str(file), "/data/local/tmp/embed.json")
    adb("shell", f"run-as {APP} cp /data/local/tmp/embed.json files/embed.json; rm /data/local/tmp/embed.json")
    adb("shell", f"am start -n {APP}/.SampleActivity --es embed embed.json")
    end = time.time() + seconds
    while time.time() < end:
        time.sleep(2)
        out = subprocess.run(["adb", *(["-s", os.environ["ANDROID_SERIAL"]] if "ANDROID_SERIAL" in os.environ else []), "exec-out", f"run-as {APP} cat files/vectors.json"], capture_output=True).stdout
        if out.strip().endswith(b"]"):
            return {r["name"]: r for r in json.loads(out)}
        if not adb("shell", f"pidof {APP} || true").strip():
            sys.exit("The sample app stopped")
    sys.exit("The sample app gave no result")


def cut(vector, size):
    """A shorter vector is the first part of the full one, with length 1 again."""
    length = sum(x * x for x in vector[:size]) ** 0.5
    return [x / length for x in vector[:size]]


def score(questions, notes, right):
    ranks = []
    for q, want in zip(questions, right):
        order = sorted(range(len(notes)), key=lambda n: -sum(a * b for a, b in zip(q, notes[n])))
        ranks.append(order.index(want) + 1)
    return sum(r == 1 for r in ranks), sum(r <= 5 for r in ranks), ranks


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--label")
    label = parser.parse_args().label
    rows = [line.split("|") for line in SET]
    assert len(rows) == 50 and all(len(r) == 5 for r in rows)
    questions = [r[0] for r in rows]
    # The right note is not always the first one of its group.
    notes, right = [], []
    for i, r in enumerate(rows):
        group = r[2:]
        group.insert(i % 4, r[1])
        right.append(len(notes) + i % 4)
        notes += group
    plain = {"questions": questions, "notes": notes}
    labelled = {"questions": [f"task: search result | query: {q}" for q in questions], "notes": [f"title: none | text: {n}" for n in notes]}
    def job(name, texts, size=768):
        return {"name": name, "inputs": [{"text": t} for t in texts], "size": size}

    jobs = [job("load", ["hello"])]
    for name, texts in (("none", plain), ("labels", labelled)):
        jobs += [job(f"{name}-{kind}", texts[kind]) for kind in texts]
    jobs += [job(f"cut-{size}", questions[:5], size) for size in (256, 128)]
    jobs += [job(f"length-{words}", [" ".join(f"word{(k * 7 + n) % 97}" for k in range(words)) for n in range(4)]) for words in (10, 50, 200, 450)]
    adb("shell", f"am force-stop {SERVER}")  # so the first text also loads the model
    got = ask(jobs)
    for size in (256, 128):
        off = max(abs(a - b) for v, w in zip(got[f"cut-{size}"]["vectors"], got["none-questions"]["vectors"]) for a, b in zip(v, cut(w, size)))
        assert off < 1e-3, f"Nimbus AI's vectors of {size} numbers are not the first part of the full ones: {off}"
    lines = ["| Labels | Numbers | Right note first | In the first five |", "|---|---|---|---|"]
    best = 0
    for name in ("none", "labels"):
        for size in (768, 256, 128):
            first, five, ranks = score(*([cut(v, size) for v in got[f"{name}-{kind}"]["vectors"]] for kind in ("questions", "notes")), right)
            if (name, size) == ("labels", 768): best = five
            lines.append(f"| {'Yes' if name == 'labels' else 'No'} | {size} | {first} of 50 | {five} of 50 |")
            print(name, size, "missed:", [(questions[i][:40], r) for i, r in enumerate(ranks) if r > 1])
    lines += ["", "| Case | Time for one text |", "|---|---|", f"| The first text, with the start of Nimbus AI and the load of the model | {got['load']['ms']} ms |"]
    lines += [f"| A note of about 10 words | {got['labels-notes']['ms'] / len(notes):.0f} ms |"]
    lines += [f"| {words} invented words | {got[f'length-{words}']['ms'] / 4:.0f} ms |" for words in (10, 50, 200, 450)]
    table = "\n".join(lines)
    print("\n" + table)
    if label:
        phone = adb("shell", "getprop ro.product.model").decode().strip()
        (HERE / "results" / f"{label}-embeddings.md").write_text(
            f"# Search quality of {label}\n\n{phone} · EmbeddingGemma 2 Text 270M · CPU · 50 questions, 200 notes, in 6 languages and across languages · one run\n\n{table}\n")
    print("PASSED" if best >= LIMIT else f"FAILED: below {LIMIT}")
    sys.exit(best < LIMIT)


if __name__ == "__main__":
    main()
