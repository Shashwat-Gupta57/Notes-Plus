"""Makes a packaged Notes+ start faster. Used by both package scripts, in two steps:

  python startup.py module <all.jar> <out.jar> <JDK home>    the app as a Java module, for jpackage
  python startup.py archive <app image> <JDK home>           the classes it starts with, ready to load

Java loads thousands of classes at every start. A CDS archive keeps them ready, but one covering an
ordinary jar works only in the very folder it was made in, so it would do nothing once installed.
Classes inside the app's own Java runtime don't have that limit, so the whole app (its libraries and
JavaFX with it) goes in there as one module, and the runtime's own archive is made from what a real
start loads. SQLite's native library goes beside it too: it was unpacked to the temp folder at every start.
"""
import json, os, re, shutil, sqlite3, subprocess, sys, tempfile, time, zipfile

WINDOWS = os.name == 'nt'
EXE = '.exe' if WINDOWS else ''
MAIN = 'notes.plus/org.flexstudios.notes.plus.Main'
MODULE = '''open module notes.plus {
    requires java.desktop; requires java.sql; requires java.net.http; requires java.logging; requires java.naming;
    requires java.xml; requires java.management; requires jdk.unsupported; requires jdk.httpserver;
    provides java.sql.Driver with org.sqlite.JDBC;
}
'''


def module(jar, out, jdk):
    services = {'META-INF/services/java.sql.Driver'}  # What MODULE's "provides" stands in for.
    with zipfile.ZipFile(jar) as a, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as b:
        for i in a.infolist():
            if i.filename.startswith('META-INF/versions/') or i.is_dir():
                continue  # Only a GraalVM helper of SQLite's; a module can't hold that folder.
            if i.filename.startswith('META-INF/services/') and i.filename not in services:
                sys.exit(f'{i.filename}: a library offers a service, which MODULE has to provide too')
            b.writestr(i, a.read(i))
    with tempfile.TemporaryDirectory() as t:
        source = os.path.join(t, 'module-info.java')
        with open(source, 'w') as f:
            f.write(MODULE)
        subprocess.run([os.path.join(jdk, 'bin', 'javac' + EXE), '-d', t, '--patch-module', 'notes.plus=' + jar, source], check=True)
        subprocess.run([os.path.join(jdk, 'bin', 'jar' + EXE), '--update', '--file', out, '-C', t, 'module-info.class'], check=True)


def archive(image):
    image = os.path.abspath(image)
    app = os.path.join(image, 'app') if WINDOWS else os.path.join(image, 'lib', 'app')
    runtime = os.path.join(image, 'runtime') if WINDOWS else os.path.join(image, 'lib', 'runtime')
    java = os.path.join(runtime, 'bin', 'java' + EXE)
    home = tempfile.mkdtemp(prefix='notes-startup-')
    started = os.path.join(home, 'instance.json')  # Written once the window is up.

    # The native library, from the module itself.
    library = 'sqlitejdbc.dll' if WINDOWS else 'libsqlitejdbc.so'
    subprocess.run([os.path.join(sys.argv[3], 'bin', 'jimage' + EXE), 'extract', '--dir', os.path.join(home, 'x'), '--include',
                    'regex:.*/x86_64/' + re.escape(library), os.path.join(runtime, 'lib', 'modules')], check=True)
    found = [os.path.join(d, library) for d, _, files in os.walk(os.path.join(home, 'x'))
             if library in files and ('Windows' if WINDOWS else os.sep + 'Linux' + os.sep) in d]
    if len(found) != 1:
        sys.exit(f'Expected one {library}, found {found}')
    shutil.copyfile(found[0], os.path.join(app, library))
    with open(os.path.join(app, 'Notes+.cfg'), 'a', encoding='utf-8', newline='') as f:
        f.write(f'java-options=-Dorg.sqlite.lib.path=$APPDIR\njava-options=-Dorg.sqlite.lib.name={library}\n')

    def start(java, *options):
        """Runs the app on the throwaway profile until its window has been up a moment. Nothing goes online."""
        if os.path.exists(started):
            os.remove(started)
        p = subprocess.Popen([java, *options, '-Xmx1g', '-XX:+UseSerialGC', '-Dfile.encoding=UTF-8', '-Dnotes.home=' + home, '-Dnotes.emulator=127.0.0.1:1',
                              '-Dhttps.proxyHost=127.0.0.1', '-Dhttps.proxyPort=1', '-Dorg.sqlite.lib.path=' + app,
                              '-Dorg.sqlite.lib.name=' + library, '-m', MAIN],
                             cwd=home, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        until = time.time() + 60
        while not os.path.exists(started) and p.poll() is None and time.time() < until:
            time.sleep(0.2)
        up = os.path.exists(started)
        time.sleep(4 if up else 0)
        p.kill()
        p.wait()
        if not up:
            sys.exit('Notes+ did not start')

    start(java)  # Makes the database.
    now = int(time.time() * 1000)
    db = sqlite3.connect(os.path.join(home, 'notes.db'))
    for i, (kind, content, data) in enumerate([
            ('TEXT', 'Some **words** and a [[link]]', None),
            ('LIST', '- [ ] Milk\n- [x] Bread', {'items': [{'text': 'Milk', 'done': False}, {'text': 'Bread', 'done': True}]}),
            ('JOURNAL', 'A day', {'day': now, 'mood': '\U0001F642'}),
            ('MINDMAP', '- Idea', {'nodes': [{'id': 1, 'text': 'Idea', 'x': 0, 'y': 0, 'parent': -1}], 'links': []})]):
        db.execute('insert into notes (title, content, timestamp, type, data, uuid) values (?, ?, ?, ?, ?, ?)',
                   (kind.title(), content, now - i, kind, data and json.dumps(data), f'00000000-0000-0000-0000-00000000000{i}'))
    db.commit()
    db.close()
    # Past the first run's questions, so it starts as it does every day.
    os.makedirs(os.path.join(home, 'vault'), exist_ok=True)
    with open(os.path.join(home, 'vault', 'keyring.json'), 'w') as f:
        f.write('{"version":1,"entries":{}}')
    with open(os.path.join(home, 'prefs.json'), 'w') as f:
        json.dump({'lock_setup_done': 'true'}, f)

    # With a file kept open in the Editor: its page's classes are ready too.
    os.makedirs(os.path.join(home, 'editor'), exist_ok=True)
    with open(os.path.join(home, 'editor', '0.json'), 'w') as f:
        json.dump({'at': 1, 'text': 'Some words', 'caret': 0}, f)

    classes, log = os.path.join(home, 'classes.lst'), os.path.join(home, 'load.log')
    start(java, '-XX:DumpLoadedClassList=' + classes)
    subprocess.run([java, '-Xshare:dump', '-Xmx1g', '-XX:SharedClassListFile=' + classes, '-m', MAIN], check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    size = 0
    for folder, _, files in os.walk(runtime):
        for f in files:
            if f.endswith('.jsa'):
                os.chmod(os.path.join(folder, f), 0o644)  # Java makes it read-only, which an update couldn't replace.
                size += os.path.getsize(os.path.join(folder, f))

    # The check, as an installed copy is: elsewhere, a space in the path, new dates, the original not there.
    elsewhere = tempfile.mkdtemp(prefix='notes startup ')
    aside = image + '.aside'
    os.rename(image, aside)
    try:
        there = os.path.join(elsewhere, 'Notes+')
        shutil.copytree(aside, there, copy_function=shutil.copyfile if WINDOWS else lambda a, b: (shutil.copyfile(a, b), shutil.copymode(a, b)))
        app = os.path.join(there, os.path.relpath(app, image))
        start(os.path.join(there, os.path.relpath(java, image)), '-Xlog:class+load=info:file=' + os.path.basename(log))
    finally:
        os.rename(aside, image)
    with open(log, encoding='utf-8', errors='replace') as f:
        lines = f.readlines()
    ready, slow = sum('shared objects' in l for l in lines), sum('source: jrt:' in l for l in lines)
    shutil.rmtree(elsewhere, ignore_errors=True)
    shutil.rmtree(home, ignore_errors=True)
    if ready < 2000 or slow > ready / 10:
        sys.exit(f'The archive does little in an installed copy: {ready} classes ready, {slow} not')
    print(f'Startup archive: {size / 1048576:.0f} MB; in a copy elsewhere {ready} classes come from it, {slow} do not')


if sys.argv[1] == 'module':
    module(*sys.argv[2:5])
else:
    archive(sys.argv[2])
