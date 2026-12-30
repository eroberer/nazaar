# Nazaar

🔗 **Website:** [eroberer.github.io/nazaar](https://eroberer.github.io/nazaar/) ·
**Download:** [latest release](https://github.com/eroberer/nazaar/releases/latest) ·
[Installation](#installation)

Paste a pull request link from your company's own Bitbucket server, press **Review**, and read the result on the page.

Nazaar reads the pull request and the project's skills from Bitbucket, sends them to a model behind your company's
Bifrost gateway, and shows short comments that open for details and say what to do. Each comment links to its line in
Bitbucket and can be copied. Nazaar itself never writes anything to Bitbucket.

The page and the comments are in Turkish at first. To change them to English, open Settings with the gear at the top
right and choose English under **Dil / Language**. The first screen has a link to a built-in sample review, which works
without any settings.

## Screenshots

All names and addresses in these pictures are made up.

**Open pull requests.** Pick one from the list, or paste a link. The ones that Nazaar has already reviewed are marked.

![The list of open pull requests](docs/list.png)

**Waiting.** Shows which step the review is at. Clear stops the review.

![A review in progress](docs/waiting.png)

**Result.** Each finding opens to show why it matters, what to do and, often, the corrected code.

![The findings of a review, with one opened](docs/result.png)

**Settings.** Addresses, token, key, model and language. The models come from your Bifrost.

![Settings with the list of models](docs/settings.png)

**Dark theme.** The button at the top right switches between light and dark.

![The same result in the dark theme](docs/dark.png)

## Installation

There is no installer: Nazaar is one folder that you unpack and start.

1. **Get Java 17 or newer.** Check with `java -version`. If it is missing or older, install it, for example from
   [Adoptium](https://adoptium.net).
2. **Download** `nazaar-v….zip` from the [latest release](https://github.com/eroberer/nazaar/releases/latest) and unpack
   it. You get a folder named `nazaar`.
3. **Start it.** Open a terminal in that folder and run:

   ```
   java -jar nazaar.jar
   ```

4. **Open** http://localhost:6297 in your browser. Settings opens by itself until everything needed is filled in. To look
   around first, close it and choose the sample review, which needs no settings.
5. **Connect it.** Enter your Bitbucket address and access token, and your Bifrost address, API key and model. The next
   two sections explain where they come from.

To stop Nazaar, press `Ctrl+C` in the terminal.

### Optional: settings in a file

To fill in the addresses and the model for everyone who uses this copy, enter them in `application.yml` in the unpacked
folder. Leave tokens and keys out of this file. It is read from the folder you start Nazaar from. Restart Nazaar after
changing it. If port 6297 is taken, change `server.port` there.

### Update or remove

To update, download the new version and replace only `nazaar.jar`. Keep your `application.yml`. It keeps its own address
and port, so compare it with the new one. When the address or port changes, the browser asks for the settings again. To
remove Nazaar, press **Clear all** in Settings, stop it and delete the folder.

### Run it from the source code

You need Java 17 or newer and Maven.

```
git clone https://github.com/eroberer/nazaar.git
cd nazaar
mvn spring-boot:run
```

Run the tests with `mvn test`. To use your own settings, copy `release/application.yml` to the top folder of the project.
Git ignores that copy.

## Connect Bitbucket

1. In Bitbucket, create an HTTP access token with **read** permission for projects and repositories.
2. In Nazaar, open Settings (the gear at the top right). Enter the Bitbucket address, such as
   `https://git.example.com`, and the token.

Nazaar only reads from Bitbucket. It never writes anything there.

If Nazaar says that the secure connection failed, Java may not trust your company's certificate. On Windows, start it
with `java "-Djavax.net.ssl.trustStoreType=Windows-ROOT" -jar nazaar.jar` to use the certificates that
Windows trusts. Elsewhere, add the certificate to a Java trust store.

The first screen then lists the open pull requests that involve you and were opened or updated in the last seven days,
ten at a time. Press **Review** next to one, or paste a link. Older ones are not listed, but you can still review them by
their link. The list belongs to the owner of the token, so it may stay empty with a project or repository token,
which belongs to no person. Pasting a link still works then.

## Connect Bifrost

In Settings, enter the Bifrost address and the API key. Nazaar then asks Bifrost for its models (`/v1/models`), and you
pick one from the list. When Bifrost does not list its models, type the name as Bifrost knows it, such as
`provider/model-name`. For a review, Nazaar calls `/v1/chat/completions`. It sends the key as a bearer token.

- **Slow model:** Nazaar asks for the answer in pieces, so that a proxy does not close a quiet connection. The whole
  review may take `app.review.time-limit`, 30 minutes by default. The list of models may take one minute.
- **Lost connection:** Nazaar sends the request again after 5, 15 and 30 seconds (`app.review.retry-waits`), then tells you
  what went wrong.
- **Usage limit (429):** Nazaar waits as long as Bifrost asks, or 5, 10, 20 and 40 seconds, and tries again within the time
  limit. If this happens often, lower `app.review.parallel-requests` and `app.review.max-reviews`. Both together decide
  how many requests reach Bifrost at once: nine by default.

The code of the pull request goes to that model. Make sure your company allows this for the model you choose.

These values in `application.yml` control the requests:

| Setting under `app.review` | Meaning |
| --- | --- |
| `max-request-length` | The most characters per request. The default, 300000, is roughly 75000 to 100000 tokens. A larger pull request is split. Lower it for a small model. |
| `max-related-length` | The most characters of related classes that the model may open for its second look. Lower is faster, higher can find more regressions. |
| `parallel-requests` | How many requests run at the same time. Try 1 if your LLM serves only one at a time. |
| `max-reviews` | How many pull requests are reviewed at the same time. More of them wait for their turn. |
| `time-limit` | How long to wait for the model, for the whole review. |
| `retry-waits` | The waits before each new try when the connection to the model fails. |
| `check-findings` | Whether the model checks its own findings and removes the wrong ones. |
| `skip-files` | Changed files that are not reviewed, such as lock files and generated code. |

When something could not be read or reviewed, the page says so above the comments.

## Copies of your repositories

The first review of a repository downloads the newest state of the target branch with git. Later reviews fetch only
what changed since, and several reviews of one repository share the same copy. You do not need to install git. Nazaar
only downloads: it never pushes, and it does not write the token into the copy.

The copies hold your company's code, unencrypted, in the folder `repositories` next to the app. In `application.yml`,
`app.repositories.folder` changes the folder, and an empty value keeps nothing on disk. Copies that were not used for
30 days are deleted (`app.repositories.keep`). You can also delete the folder yourself while Nazaar is not running.

Before Nazaar uses a copy, Bitbucket has to show the pull request to the user's own token. If git over HTTP is turned
off in Bitbucket, Nazaar downloads a zip file for each new commit instead.

## Share a review

While a review is open, the address bar shows a short link such as `http://<address>:6297/SHOP/orders/42`. **Share** copies
it. Whoever opens it sees the same review: at the same stage while it runs, or the finished one. **Clear** goes back to the
list and removes the link from the address bar.

- The link holds only the project, repository and number. Everyone needs their own settings, and Bitbucket has to show
  them the pull request. The link means the Bitbucket server in their settings.
- People who use Nazaar in different languages get separate reviews, because the model writes in one language.
- If you open Nazaar as `localhost`, the link gets this computer's network address instead. If that is not the right one,
  for example behind a proxy, set `app.address` in `application.yml`.

Only three reviews run at the same time (`app.review.max-reviews`), and up to 50 more wait for their turn. Beyond that,
Nazaar asks people to try again later, so that many requests cannot use up the memory.

## Saved reviews

Nazaar keeps the last finished review of each pull request, one for each language. While the pull request has no new
commit, everyone who opens it sees that review at once, without another request to the model. The list marks such pull
requests as reviewed, or says that there are new commits since. **Review again** replaces the saved review. When two
people start the same review at the same time, it runs once and both see it.

- Bitbucket first has to show the pull request to the user's own token. Only then does Nazaar show its review or mark.
- A review is saved only when nothing went wrong. One with a failed request to the model, or without the related files,
  is not.
- A new commit counts, but a change of the target branch, the skills or the model does not. Use **Review again** then.

The reviews are in the folder `reviews` next to the app. They hold some of your company's code, unencrypted, but no
tokens or keys. `app.reviews.folder` changes the folder, and an empty value saves nothing. Reviews are deleted after 90
days (`app.reviews.keep`).

## Where secrets go

The settings, with the token and the key, are saved in the browser's local storage until you press **Clear all** in
Settings. Anyone who can use your browser profile can read them, so do not save them on a shared computer. They are sent
to Nazaar with each request, and Nazaar does not save or log the token or the key. It sends the token only to the
Bitbucket address and the key only to the Bifrost address in Settings, never to another server named in a link.

Tokens and keys never go to the log. The web server and the libraries would write whole requests to their detailed
logs, so Nazaar keeps those switched off, and `logging.level` cannot switch them on. Errors are logged without their
text, which could quote a secret. `SecretLeakTest` checks this with marked secrets and the most detailed logging. Two
things are outside Nazaar's control: Java's own debug options, such as `-Djavax.net.debug`, and the logs of your
Bitbucket, Bifrost or a proxy between them. If you set `logging.config` to your own file, this protection is lost.

## What the model sees

Nazaar asks in two steps, so that a review stays short. The first request holds the changed lines, the methods around
them, and only those lines of other classes that use the change. The model reports what it finds and names the files it
wants to read. A second request follows only when there are findings to check or files to open. It holds those files and
the changes they belong to. Classes that use a method, constructor or field that is gone or is declared differently now
are opened even when the model does not ask.

- The changed lines, the methods around them, and what else the changed files declare. The model can ask for a whole file.
- Where the pull request uses the names it adds, such as a new constant that another changed class uses. When a large
  pull request is split, each request also gets the changes in the files that belong to it.
- Related files that did not change: those that use the changed code, where regressions show up, and those that the
  changed code uses. Nazaar also goes one step further: when `InvoiceService` calls the changed method, it includes the
  classes that call `InvoiceService` for it. It looks for type, method and field names in the target branch and does not
  compile the code, so it can miss calls made through reflection, configuration, a longer chain or another repository.
- The skills.

A size limit applies, so the files that matter most go first. The page lists which files the model opened and which it
did not read in full.

## Skills

Nazaar reads every `SKILL.md` in the repository, from the pull request's target branch. That way, a pull request cannot
change the rules it is reviewed by. A skill is named after its folder. For example, `.skills/logging/SKILL.md`:

```markdown
Use SLF4J for logging. Never use System.out.
Never log personal data.
```

Skills may fill half of a request. When they are longer, the page names those that were left out. Raise
`max-request-length` then, if your model can read more.

To add skills that apply to every project, set `app.skills-folder` in `application.yml` to a folder on the computer that
runs Nazaar.

## Before you share it with others

Anyone on your network can open Nazaar at `http://<address of your computer>:6297`, unless a firewall blocks it. To
allow only your own computer, set `server.address` to `127.0.0.1` in `application.yml`. Before others use it:

- Put it behind HTTPS. Otherwise tokens cross the network unprotected.
- Keep the address the same. The browser saves the settings for one address only.
- Limit who can reach it. Anyone who can will be able to make it send requests to an address of their choice.

## Publish a new version

First set the new version in `pom.xml` and in `src/main/resources/application.yml` (`app.version`), which the page shows at
the bottom. Commit and push that. GitHub Actions runs the tests on every push. Pushing a version tag also creates a release
with the download. It stops if the tag and the version differ.

```
git tag v1.2.3
git push origin v1.2.3
```

This repository is public. Never commit tokens, company addresses or company skills. Git ignores `application.yml`,
`config/`, `skills/`, `repositories/` and `reviews/` in the top folder, so keep your own copies there.

## Where things are

| Package | What it does |
| --- | --- |
| `pullrequest` | The pull request link and data, and the sample |
| `bitbucket` | Reads from Bitbucket |
| `related` | Finds the unchanged files that matter for a change, and how the changed files depend on each other |
| `bifrost` | Writes the request to the model and reads its answer |
| `review` | Brings together the pull request, skills and findings |
| `web` | The page |

All texts are in `src/main/resources/messages.properties` (English) and `messages_tr.properties` (Turkish).

The name is set by `app.name` in `application.yml`. The page font ships with the app, so the page loads
nothing from the internet.

## Technologies

| Technology | Version | What it is for |
| --- | --- | --- |
| Java | 17 | The language of the app |
| Maven | 3 | Builds the app and runs the tests |
| Spring Boot | 4.1.4 | Starts and configures the app |
| Spring MVC | 7.0.12 | Answers the requests from the page and calls Bitbucket and Bifrost |
| Apache Tomcat | 11.0.30 | The web server inside the app |
| Thymeleaf | 3.1.7 | Turns the results into HTML |
| Jackson | 3.1.9 | Reads and writes JSON |
| Eclipse JGit | 7.8.1 | Downloads repositories with git, without a git installation |
| Logback | 1.5.38 | Writes the log |
| HTML, CSS and JavaScript | – | The page, without a framework or a build step |
| JUnit and AssertJ | 6.0.3 and 3.27.7 | The tests |
| GitHub Actions | – | Tests every push and publishes the releases |

Nazaar works with these services, which are not part of it:

- **Bitbucket Data Center**, through its REST API and git over HTTP
- **Bifrost**, the LLM gateway, through its OpenAI-compatible API

Nazaar has no database. It keeps saved reviews and repository copies as files.

## Licence

Nazaar has the [MIT licence](LICENSE). The font Source Serif 4 has its own licence, the
[SIL Open Font License](src/main/resources/static/fonts/source-serif-4-license.txt). The libraries inside the app also
keep their own licences, which are listed in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
